// Behavior test for desktop/src/input_guard.js. Runs without a DOM: the guard
// only binds event listeners and inspects the event, so a stub collector is
// enough to exercise the real script. Run with: node desktop/tests/input_guard.test.mjs
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import vm from 'node:vm';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const workspace = readFileSync(join(root, 'desktop/src/workspace.rs'), 'utf8');
const rangeSection = workspace.split('const BLOCKED_CHAR_RANGES')[1].split('];')[0];
const ranges = [...rangeSection.matchAll(/\(0x([0-9a-fA-F]+), 0x([0-9a-fA-F]+)\)/g)].map((match) => [
  Number.parseInt(match[1], 16),
  Number.parseInt(match[2], 16),
]);
assert.ok(ranges.length >= 4, 'BLOCKED_CHAR_RANGES should declare at least four ranges');

const classText = ranges
  .map(([low, high]) => `\\u${low.toString(16).padStart(4, '0')}-\\u${high.toString(16).padStart(4, '0')}`)
  .join('');
const source = readFileSync(join(root, 'desktop/src/input_guard.js'), 'utf8').replaceAll(
  '__BLOCKED_CLASS__',
  classText,
);
assert.ok(!source.includes('__BLOCKED_CLASS__'), 'placeholder should be replaced');

const listeners = [];
vm.runInNewContext(source, {
  addEventListener: (type, handler, capture) => listeners.push({type, handler, capture}),
}, {filename: 'input_guard.js'});

assert.deepEqual(
  listeners.map((listener) => listener.type).sort(),
  ['beforeinput', 'keydown', 'keypress', 'paste'],
  'guard should bind exactly four listeners',
);
assert.ok(listeners.every((listener) => listener.capture), 'listeners must run in the capture phase');

const fire = (type, event) => {
  const bound = listeners.filter((listener) => listener.type === type);
  assert.ok(bound.length > 0, `no listener for ${type}`);
  const target = {
    isComposing: false,
    cancelable: true,
    data: null,
    key: undefined,
    defaultPrevented: false,
    propagationStopped: false,
    preventDefault() {
      this.defaultPrevented = true;
    },
    stopImmediatePropagation() {
      this.propagationStopped = true;
    },
    ...event,
  };
  for (const listener of bound) listener.handler(target);
  return target;
};

const blocked = (type, event) => {
  const result = fire(type, event);
  assert.ok(result.defaultPrevented, `${type} should call preventDefault`);
  assert.ok(result.propagationStopped, `${type} should stop propagation`);
};

const passed = (type, event) => {
  const result = fire(type, event);
  assert.ok(!result.defaultPrevented, `${type} should not call preventDefault`);
  assert.ok(!result.propagationStopped, `${type} should not stop propagation`);
  return result;
};

// 函数键码：Delete(U+F728)、方向键、F1，以及连续出现（可发现正则误用 /g 的情况）。
blocked('keydown', {key: '\uF728'});
blocked('keydown', {key: '\uF700'});
blocked('keydown', {key: '\uF704'});
blocked('keydown', {key: '\uF728\uF728'});
blocked('keypress', {key: '\uF728'});
blocked('beforeinput', {data: '\uF728', inputType: 'insertText'});
blocked('beforeinput', {data: '\uF728\uF728', inputType: 'insertText'});
blocked('beforeinput', {data: '\u007F', inputType: 'insertText'});
// data 缺失时回退到 key。
blocked('beforeinput', {data: null, key: '\uF728'});
// 混合内容整段取消，脚本不改写页面。
blocked('beforeinput', {data: 'a\uF728b', inputType: 'insertText'});
// 拖放等只在 dataTransfer 上带文本。
blocked('beforeinput', {
  data: null,
  inputType: 'insertFromDrop',
  dataTransfer: {getData: () => 'drop\uF728'},
});
// 粘贴：含坏字符取消，正常粘贴放行。
blocked('paste', {clipboardData: {getData: () => 'x\uF728y'}});
passed('paste', {clipboardData: {getData: () => 'plain text'}});

// 正常输入与按键名不受影响。
passed('keydown', {key: 'Delete'});
passed('keydown', {key: 'Backspace'});
passed('keydown', {key: 'ArrowLeft'});
passed('beforeinput', {data: 'a', inputType: 'insertText'});
passed('beforeinput', {data: '中😀', inputType: 'insertText'});
passed('beforeinput', {data: '', inputType: 'insertText'});
passed('beforeinput', {data: null, inputType: 'deleteContentBackward'});
passed('keydown', {key: '\u0009'});

// 边界码位。
passed('beforeinput', {data: '\uF6FF'});
blocked('beforeinput', {data: '\uF700'});
blocked('beforeinput', {data: '\uF747'});
passed('beforeinput', {data: '\uF748'});
blocked('beforeinput', {data: '\u007F'});
passed('beforeinput', {data: '\u000A'});
passed('beforeinput', {data: '\u000D'});
blocked('beforeinput', {data: '\u0000'});

// 不可取消的事件不能拦截，也不能阻断页面处理器。
const notCancelable = passed('beforeinput', {data: '\uF728', cancelable: false});
assert.ok(!notCancelable.defaultPrevented);

// 输入法组合期间不拦截，避免破坏 composition。
passed('beforeinput', {data: '\uF728', isComposing: true});
passed('keydown', {key: '\uF728', isComposing: true});

// 守卫不得读写页面状态或补发事件。
for (const forbidden of ['document.', 'execCommand', 'dispatchEvent', 'innerHTML', 'textContent', '.value', 'getSelection']) {
  assert.ok(!source.includes(forbidden), `guard must not touch page state: ${forbidden}`);
}

console.log(`input guard OK: ${listeners.length} listeners, ${ranges.length} ranges`);