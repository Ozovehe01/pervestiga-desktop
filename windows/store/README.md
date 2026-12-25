# The Microsoft Store

The same app as the installer, as an MSIX package. The Store signs it, so Windows doesn't warn about it, and updates it. An
account is free, for a person and for a company.

Every run of the Windows workflow packs it, installs it, runs a cell and a terminal in it, removes it, and gives it the Store's
own test. The package is the run's artifact `pervestiga-store`.

## Once

1. Register at [storedeveloper.microsoft.com](https://storedeveloper.microsoft.com), as a person or as a company. The kind of account can't be changed later.
2. In [Partner Center](https://partner.microsoft.com/dashboard), under **Apps and games**, choose **New product**, **MSIX or PWA app**, and reserve the name **Pervestiga**.
3. Under **Product management**, **Product identity**, copy three values into `identity.json`, and set `reserved` to `true`:

   | Partner Center | `identity.json` |
   | --- | --- |
   | Package/Identity/Name | `name` |
   | Package/Identity/Publisher | `publisher` |
   | Package/Properties/PublisherDisplayName | `publisherName` |

   They aren't secret. Every package has them.

## Each version

Download `pervestiga-store` from the newest run on `main`, and send `Pervestiga.msix` in as a new submission. Version 0.1.35 is
1.1.35.0 in the Store, which doesn't take a first number of 0.

## What the submission asks

| Field | Answer |
| --- | --- |
| Category | Developer tools |
| Price | Free |
| Privacy policy | https://pervestiga.vercel.app/privacy |
| Website | https://pervestiga.vercel.app |
| Why `runFullTrust` | Pervestiga is a desktop app (Win32). It runs the user's own Python cells and terminal commands in folders the user can open. |

**Short description**

> A lab notebook on your own computer. Every note is a real folder, with its text, code cells, data and results.

**Description**

> Pervestiga is a lab notebook that stays on your computer. Write what you are trying to find out, run Python in cells beside the text, and keep what came of it in one place.
>
> Every note is a folder you can open, copy, or keep in git. Its cells, its terminal and any other program work on the same files.
>
> No account is needed for notes, cells and the terminal. Sign in to run a cell on a cloud GPU, work with the Assistant, or keep the notes you choose in Pervestiga cloud, on all your devices.
>
> Python is downloaded the first time you run a cell.

**Notes for certification**

> Without signing in: make a note, add a cell with print(1 + 1), and press Ctrl+Enter. The first run downloads Python and takes about a minute. Ctrl+` opens the terminal. The Assistant, cloud runs and Pervestiga cloud need an account.

The testers need an account for the last three: give them one made for it, in the same field.
