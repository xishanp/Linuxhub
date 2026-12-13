#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
IMAGE=${IMAGE:-docker.m.daocloud.io/library/ubuntu:24.04}

docker run --rm --platform linux/arm64 \
  -v "$ROOT:/src" \
  -w /src \
  "$IMAGE" \
  sh -eu -c '
    apt-get -o Acquire::ForceIPv4=true update >/dev/null
    DEBIAN_FRONTEND=noninteractive apt-get -o Acquire::ForceIPv4=true install -y --no-install-recommends \
      ca-certificates gcc libc6-dev >/dev/null

    # The parser and fallback model table are shared with the target binary.
    gcc -std=c11 -O2 -Wall -Wextra -Werror \
      -DHUSK_GPU_PROBE_SELFTEST \
      -Itools/husk-gpu-probe \
      tools/husk-gpu-probe/husk-gpu-probe.c \
      -o /tmp/husk-gpu-probe-selftest
    /tmp/husk-gpu-probe-selftest

    gcc -std=c11 -O2 -Wall -Wextra -Werror \
      -D_FILE_OFFSET_BITS=64 -s \
      -Itools/husk-gpu-probe \
      tools/husk-gpu-probe/husk-gpu-probe.c \
      -o /tmp/husk-gpu-probe
    install -m 0755 /tmp/husk-gpu-probe tools/husk-gpu-probe/husk-gpu-probe
    install -m 0755 /tmp/husk-gpu-probe app/src/main/assets/husk/mali-vk-newgen/husk-gpu-probe
    sha256sum tools/husk-gpu-probe/husk-gpu-probe
  '
