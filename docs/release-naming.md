# LinuxHub Release Naming

## Current GNOME desktop

- Desktop family: `Myth`
- Display name: `LinuxHub`
- Android application ID: `com.linuxhub.myth`
- Current version name: `Myth-NewYearsDay`

`Myth-NewYearsDay` identifies the current GNOME desktop release; the app display name
remains `LinuxHub`.

## Android fields

- `applicationId` uses the scheme `com.linuxhub.<desktop-family>`.
- The `app` segment and numeric `v2` suffix are no longer used in the
  application ID.
- `versionName` uses the full public `Myth-<release name>` form and contains no numeric version.
- `versionCode` remains an internal, monotonically increasing integer. It is
  required by Android for upgrade ordering and is not shown as the public
  version.

## Release names

LinuxHub release names are one-off names chosen per release; most earlier
releases use Greek mythology, and 209 is named for the holiday it ships on
(New Year's Day). New releases always use a different name. The order is
tracked separately; alphabetical or mythological order does not determine
Android upgrade order.

Current version:

```text
Myth-NewYearsDay
```

The next name has not been assigned yet. Do not append `Alpha`, `Beta`, or a
numeric suffix to a public release name. Preview builds, if needed later, use a
separate explicit channel name.

## Other desktop lines

The Ubuntu 26.04 + KDE Plasma / KWin 6.6 Anland line is in grayscale testing
(`README.md` / `README_EN.md`). Its public version name and `versionCode` are
still undecided. Do not treat it as a stable release or invent a package name
until the KDE line has its own release decision.
