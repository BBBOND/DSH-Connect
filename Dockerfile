# syntax=docker/dockerfile:1.7
#
# DSH Connect 网关发行镜像（cli + DSH Web + Node.js 运行时）。
# 依赖的镜像版本与摘要在文件顶部固定；升级时请成对更新并重新验证 amd64 / arm64。
ARG RUST_IMAGE=rust:1.90.0-bookworm@sha256:3914072ca0c3b8aad871db9169a651ccfce30cf58303e5d6f2db16d1d8a7e58f
ARG NODE_IMAGE=node:24.22.3-bookworm-slim@sha256:873f586f3794f52281bd039bf02c048a0be08fde619338f9941bad1eb6b34530

FROM ${RUST_IMAGE} AS builder

WORKDIR /src

# 只复制 CLI 源码与锁文件；发行镜像以 `container` feature 编译，启用镜像管理策略。
COPY cli/Cargo.toml cli/Cargo.lock ./cli/
COPY cli/src ./cli/src

RUN cargo build --locked --release --features container --manifest-path cli/Cargo.toml

FROM ${NODE_IMAGE} AS runtime

# 固定 DSH Web 版本；docker/package-lock.json 锁定全部 npm 传递依赖与完整性摘要。
ARG DSH_VERSION=0.3.0-rc.4

ENV DSHCTL_STATE_DIR=/home/dsh/.dshctl \
    DSH_HOME=/home/dsh/.dsh \
    DSHCTL_WORKSPACE=/workspace \
    DSHCTL_LISTEN=0.0.0.0:8048 \
    DSHCTL_PUBLIC_URL=http://127.0.0.1:8048/

RUN groupadd --gid 10001 --system dsh \
 && useradd --uid 10001 --system --gid dsh --home-dir /home/dsh \
        --create-home --shell /usr/sbin/nologin dsh \
 && chmod 0700 /home/dsh \
 && mkdir -p /home/dsh/.dshctl /home/dsh/.dsh /workspace \
 && chown dsh:dsh /home/dsh/.dshctl /home/dsh/.dsh /workspace \
 && chmod 0700 /home/dsh/.dshctl /home/dsh/.dsh /workspace \
 && mkdir -p /usr/share/doc/dsh-connect

COPY docker/package.json docker/package-lock.json /opt/dsh/

# 只用锁文件安装（npm ci 校验每个包的 integrity），不依赖首次启动时在线安装。
# DSH_VERSION 必须与 docker/package.json 及 package-lock.json 一致；升级 DSH 需同步更新
# package.json、重新生成 package-lock.json，并保持 ARG/compose/文档版本一致。
# package.json#allowScripts 显式批准 npm 安装脚本（dsh-subprocess-local、koffi、node-pty、
# protobufjs）；构建期断言 spawn-helper 可执行、koffi 可加载、node-pty 可创建 PTY。
RUN cd /opt/dsh \
 && test "$(node -p "require('/opt/dsh/package.json').dependencies['@deepseek-ai/dsh']")" = "${DSH_VERSION}" \
    || { echo "DSH_VERSION=${DSH_VERSION} must match docker/package.json and docker/package-lock.json; update package.json and regenerate the lockfile" >&2; exit 1; } \
 && npm ci --omit=dev --no-audit --no-fund \
 && mkdir -p /opt/dsh/bin \
 && ln -s ../node_modules/.bin/dsh /opt/dsh/bin/dsh \
 && test "$(/opt/dsh/bin/dsh --version)" = "${DSH_VERSION}" \
 && helper="/opt/dsh/node_modules/node-pty/prebuilds/$(node -p 'process.platform + "-" + process.arch')/spawn-helper" \
 && test -x "$helper" \
 && node -e "const koffi = require('/opt/dsh/node_modules/koffi'); const libc = koffi.load('libc.so.6'); if (typeof libc.func('int getpid()') !== 'function') process.exit(1);" \
 && node -e "const pty = require('/opt/dsh/node_modules/node-pty'); const p = pty.spawn('/bin/sh', ['-c', 'exit 0'], { name: 'xterm', cols: 80, rows: 24, cwd: '/tmp', env: process.env }); p.onExit(({ exitCode }) => process.exit(exitCode === 0 ? 0 : 1)); setTimeout(() => process.exit(2), 5000);" \
 && npm cache clean --force \
 && rm -rf /root/.npm /tmp/* \
 && chown -R root:root /opt/dsh \
 && chmod -R a+rX,go-w /opt/dsh

COPY --from=builder /src/cli/target/release/dshctl /usr/local/bin/dshctl
COPY docker/entrypoint.sh /usr/local/bin/dsh-entrypoint
COPY LICENSE THIRD_PARTY_NOTICES.md THIRD_PARTY_NOTICES_ANDROID.md THIRD_PARTY_NOTICES_CARGO.md THIRD_PARTY_NOTICES_NPM.md /usr/share/doc/dsh-connect/

RUN chmod 0755 /usr/local/bin/dshctl /usr/local/bin/dsh-entrypoint

USER 10001:10001
WORKDIR /workspace
EXPOSE 8048

HEALTHCHECK --interval=15s --timeout=12s --start-period=30s --retries=5 \
    CMD ["/usr/local/bin/dshctl", "health"]

ENTRYPOINT ["/usr/local/bin/dsh-entrypoint"]
CMD ["serve"]