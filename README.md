# Pervestiga for Windows

A lab notebook on your own computer. Each note is a real folder, and its cells, its terminal and any
other program work in it:

```
Pervestiga/Project/Note/
  note.md      the title and the text
  cells/       a file for each cell
  data/        the note's data
  results/     what each cell's last run printed and made
  .venv/       the note's own Python
  Sub-note/    a sub-note: a note of its own, with the same things in it
```

Your notes stay on your computer, and a note is yours to copy, move, or keep in git. Its sub-notes go with it. Put a note's
folder in another's and it becomes a sub-note of it; take it out and it is a note like the others. Deleting a note keeps its
sub-notes. No account is needed for notes, cells
and the terminal. By itself the app goes online for two things: Python and the packages you install, and its own updates.

Results keep up with the note. When a cell's code changes, here or by another program such as Claude Code, the cell runs
again by itself, and so do the cells that import it or name a file that changed. This starts once you have run a cell in the
note, covers the cells that run on your computer, and waits while you type. **Auto run**, above the title, turns it off.

Write `[[` and a note's title to link to it. **Map** shows how the notes connect: links and sub-notes, and which ones worked
or failed. **Figures** gathers every plot, chart and animation the notes' latest runs made.

A cell can also run in the cloud, on a GPU or in R, Julia, C, C++, Fortran or MATLAB. For that you sign in, and the cell's
code is sent to Pervestiga. What it prints and makes comes back into the note's folder.

The Assistant works in the note's folder too: it writes cells and text, runs commands, and reads and changes files. It asks
before it runs anything, until you say it needn't, and before it opens a file outside the folder. Undo puts back what it
changed there, but not in a sub-note's folder. For that you sign in, and your request and what it reads of the note are sent to Pervestiga and to the AI
provider that answers.

A note can also be saved to Pervestiga cloud, in the same project, and be the same on your other devices. It is free for
now. Only the notes you choose are sent: their text, cells and results. The files in `data/` and the packages stay on your computer. A note in the cloud can be shared:
with people you add by username, or by a link anyone can open and read.

A note can be exported as a Jupyter notebook, a web page or Markdown, and saved to a GitHub repository of yours. You allow it
once on GitHub's own page, and the terminal's git has it too. It goes straight from your computer to GitHub, without an account here. Nothing there is written over, and packages, passwords, keys
and files over 100 MB are left out.

## Get it

**[Download for Windows](https://github.com/Ozovehe01/pervestiga-desktop/releases/download/windows/Pervestiga-Setup.exe)**
(Windows 10 or 11, 64-bit). It installs for you alone and needs no administrator. The installer isn’t signed yet, so
Windows may say that it protected your PC: choose **More info**, then **Run anyway**.

The app downloads a new version by itself and installs it when you choose **Restart** in its notice. On a metered connection
it asks before it downloads, and you can turn this off in Settings.

Your notes stay in the `Pervestiga` folder if you remove the app. Mac and Linux come later.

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

Each release is set up, updated and removed on Windows before it goes out (`windows/update.ps1`). `windows/store/` makes the
Microsoft Store’s package of the same app and says how it is sent in.

`pervestiga --check result.txt` tells whether an installed app works on a computer: it runs a cell and a command in a
terminal, away from your notes, and writes what came of it.
