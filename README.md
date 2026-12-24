# Pervestiga for Windows, Mac and Linux

A research notebook that lives on your computer. Each note is a real folder, and its cells, its terminal and any
other program work in it:

```
Pervestiga/Project/Note/
  note.md      the title and the text
  cells/       a file for each cell
  data/        the note's data
  results/     what each cell's last run printed and made
  .venv/       the note's own Python
```

Nothing is sent anywhere: there is no account, and a note is yours to copy, move, or keep in git.

Being built, for Windows first. There is no download yet.

## How the repository is laid out

One app for three systems, each built, tested and released by itself.

| Folder | What is in it |
| --- | --- |
| `app/` | The app: everything that is the same everywhere. |
| `windows/`, `mac/`, `linux/` | Each system's own program around it: its shell, its folders, its installer, and its tests. |
| `shared/` | The [Android app](https://github.com/Ozovehe01/pervestiga-android) at a fixed version. The notebook itself comes from there, so there is one copy of it. |

What differs between the systems is behind one interface, [`Computer`](app/src/main/kotlin/app/pervestiga/desktop/Computer.kt),
and each system has its own workflow: a problem on one never holds back the others. While Windows is being built, the
other two are built only when they are started by hand.

## Build it

With Java 17 or later:

```sh
git clone --recurse-submodules https://github.com/Ozovehe01/pervestiga-desktop
cd pervestiga-desktop
./gradlew :windows:run     # or :mac:run, or :linux:run
./gradlew :windows:test
```

`pervestiga --check result.txt` tells whether an installed app works on a computer: it runs a cell and a command in a
terminal, away from your notes, and writes what came of it.
