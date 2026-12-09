// Injected before any page script. macOS input paths can deliver function-key
// code points (U+F700–U+F747) or control characters as printable text, which
// the editor then renders as a placeholder box.
//
// The guard only cancels those events. It never reads or writes page state and
// never dispatches synthetic events, so DSH's DOM, editor model and undo stack
// stay untouched: the client is compatible with DSH without modifying it.
(function () {
  const bad = /[__BLOCKED_CLASS__]/;
  const contains = (value) => typeof value === 'string' && bad.test(value);

  // 拖放等插入没有 data，只在 dataTransfer 上带文本；仍然只读取事件，不碰页面。
  const eventText = (event) => {
    if (typeof event.data === 'string') return event.data;
    if (event.dataTransfer) {
      try {
        return event.dataTransfer.getData('text/plain');
      } catch (error) {}
    }
    return typeof event.key === 'string' ? event.key : '';
  };

  // 混着正常文本时也整段取消：为了修补而改写页面内容会破坏 DSH 的编辑器状态，
  // 取消事件只影响这一次输入。
  const block = (event) => {
    if (event.isComposing) return;
    if (!contains(eventText(event))) return;
    if (!event.cancelable) return;
    event.preventDefault();
    event.stopImmediatePropagation();
  };

  addEventListener('beforeinput', block, true);
  addEventListener('keydown', block, true);
  addEventListener('keypress', block, true);
  addEventListener('paste', (event) => {
    const text = event.clipboardData ? event.clipboardData.getData('text/plain') : '';
    if (!contains(text)) return;
    if (!event.cancelable) return;
    event.preventDefault();
    event.stopImmediatePropagation();
  }, true);
})();
