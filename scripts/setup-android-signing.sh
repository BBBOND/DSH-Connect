#!/usr/bin/env bash
# 在本机交互验证 keystore 与私钥密码；只读原证书，成功后写入忽略的签名配置。
set -euo pipefail
set +x

KEYSTORE="${1:?用法: bash scripts/setup-android-signing.sh <keystore 路径>}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROPS="$ROOT/android/keystore.properties"
[[ -f "$KEYSTORE" ]] || { echo "找不到 keystore 文件" >&2; exit 1; }
command -v keytool >/dev/null || { echo "需要安装 JDK（包含 keytool）" >&2; exit 1; }
command -v python3 >/dev/null || { echo "需要 Python 3 写入签名配置" >&2; exit 1; }

# keytool 的 :env 只在进程环境传递密码，不把密码放进命令行参数或 shell 历史。
read -r -s -p "keystore 密码（输入不回显）: " DSH_SIGN_STORE_PASSWORD
echo
[[ -n "$DSH_SIGN_STORE_PASSWORD" ]] || { echo "未输入密码，已取消" >&2; exit 1; }
export DSH_SIGN_STORE_PASSWORD
trap 'unset DSH_SIGN_STORE_PASSWORD DSH_SIGN_KEY_PASSWORD' EXIT

LIST_OUT="$(keytool -J-Duser.language=en -J-Duser.country=US -list -v \
  -keystore "$KEYSTORE" -storepass:env DSH_SIGN_STORE_PASSWORD 2>&1)" || {
  echo "无法用这个密码打开 keystore；原证书未修改。重新运行可试另一个密码。" >&2
  exit 1
}

ALIASES=()
while IFS= read -r line; do
  [[ -n "$line" ]] && ALIASES+=("$line")
done < <(printf '%s\n' "$LIST_OUT" | sed -n 's/^Alias name: //p')
[[ "${#ALIASES[@]}" -gt 0 ]] || { echo "未找到别名" >&2; exit 1; }
echo "keystore 密码正确。找到别名："
printf '  - %s\n' "${ALIASES[@]}"
ALIAS="${ALIASES[0]}"
if [[ "${#ALIASES[@]}" -gt 1 ]]; then
  read -r -p "使用哪个别名（回车默认 ${ALIASES[0]}）: " INPUT_ALIAS
  ALIAS="${INPUT_ALIAS:-${ALIASES[0]}}"
fi

read -r -s -p "私钥密码（回车表示与 keystore 密码相同）: " DSH_SIGN_KEY_PASSWORD
echo
DSH_SIGN_KEY_PASSWORD="${DSH_SIGN_KEY_PASSWORD:-$DSH_SIGN_STORE_PASSWORD}"
export DSH_SIGN_KEY_PASSWORD
# CSR 仅输出到 /dev/null，验证私钥可读；不签发证书，不修改 keystore。
if ! keytool -J-Duser.language=en -J-Duser.country=US -certreq -alias "$ALIAS" \
  -keystore "$KEYSTORE" -storepass:env DSH_SIGN_STORE_PASSWORD \
  -keypass:env DSH_SIGN_KEY_PASSWORD >/dev/null 2>&1; then
  echo "该别名不是私钥条目，或私钥密码不正确。原证书和签名配置未修改。" >&2
  exit 1
fi

# Java Properties 必须转义反斜线、空格、Unicode 等；临时文件 600，成功后原子替换。
python3 - "$PROPS" "$KEYSTORE" "$ALIAS" <<'PY'
import os, pathlib, sys, tempfile
output = pathlib.Path(sys.argv[1]).resolve()
expected = pathlib.Path(sys.argv[1]).parent.resolve() / 'keystore.properties'
if output != expected:
    raise SystemExit('拒绝覆盖指向其他位置的签名配置链接')
values = {
    'storeFile': str(pathlib.Path(sys.argv[2]).resolve()),
    'storePassword': os.environ['DSH_SIGN_STORE_PASSWORD'],
    'keyAlias': sys.argv[3],
    'keyPassword': os.environ['DSH_SIGN_KEY_PASSWORD'],
}
def escape(value):
    raw = value.encode('utf-16-be')
    result = []
    for i in range(0, len(raw), 2):
        unit = int.from_bytes(raw[i:i+2], 'big')
        ch = chr(unit)
        if 33 <= unit <= 126 and ch not in '\\=:#!':
            result.append(ch)
        else:
            result.append('\\u%04x' % unit)
    return ''.join(result)
fd, tmp = tempfile.mkstemp(prefix='.signing-', dir=output.parent)
with os.fdopen(fd, 'w', encoding='ascii') as stream:
    stream.write(''.join(f'{key}={escape(value)}\n' for key, value in values.items()))
    stream.flush()
    os.fsync(stream.fileno())
# output 和 tmp 的父目录已限定为本项目 android/；不写 keystore 本身。
os.replace(tmp, output)
PY

echo "已验证私钥密码，并写入 android/keystore.properties（权限 600，Git 忽略）。"
echo "配置文件以 Properties 文本保存密码，请只留在本机。原 keystore 未修改。"
echo "下一步：cd android && ./gradlew :app:assembleRelease"
