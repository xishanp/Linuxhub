# Node.js 22 offline runtime

- Runtime: `/opt/node22`, exported from the verified device build
- `node -v`: `v22.11.0`
- `npm -v`: `10.9.0`
- Archive SHA-256: `8b2fddbda07e28b81b051c6fddd33d182cfa5dca0560d8304046ce556d7de153`
- Purpose: user-facing `node`, `npm`, and `npx`; Ubuntu 24.04's distro Node 18
  remains installed because Babel's Debian package and postinst depend on it.

The archive is self-contained and extracted offline. No npm/network access is
needed during container initialization.
