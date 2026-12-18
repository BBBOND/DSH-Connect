#!/bin/sh
set -eu

# 私有状态目录、DSH_HOME 与工作区都要求当前运行用户可写；不自动放宽权限。
umask 077

state_dir="${DSHCTL_STATE_DIR:-/home/dsh/.dshctl}"
dsh_home="${DSH_HOME:-/home/dsh/.dsh}"
workspace="${DSHCTL_WORKSPACE:-/workspace}"
uid="$(id -u)"

for dir in "$state_dir" "$dsh_home" "$workspace"; do
    if [ ! -d "$dir" ] || [ ! -w "$dir" ] || [ ! -x "$dir" ]; then
        echo "dsh-entrypoint: $dir must exist and be writable by uid $uid; check the volume mount ownership and mode (expected uid $uid, state dir 0700)" >&2
        exit 78
    fi
done

state_uid="$(stat -c %u "$state_dir")"
state_mode="$(stat -c %a "$state_dir")"
if [ "$state_uid" != "$uid" ] || [ "$state_mode" != "700" ]; then
    echo "dsh-entrypoint: $state_dir must be owned by uid $uid (actual $state_uid) with mode 0700 (actual $state_mode)" >&2
    exit 78
fi

exec /usr/local/bin/dshctl "$@"