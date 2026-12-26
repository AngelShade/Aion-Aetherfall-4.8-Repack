AION AETHERFALL — INSTALLER & AUTO-UPDATER HUB

HOW TO INSTALL (NEW INSTALLATION)
1. Download "Aetherfall-0.98.14.7z" (37.62 GiB) from the official Aetherfall
   Download Center or Google Drive:
   https://aetherfall-website.vercel.app/download
   https://drive.google.com/file/d/1cnAAbo9kKLPk030P03kxyF9RP-fn5z79/view?usp=sharing
   Do NOT use the old 0.86 Aetherfall-Downloader.zip setup for a new install.
   If Google Drive says "Too many users have viewed or downloaded this file
   recently", follow the workaround steps on the Download Center (add a shortcut
   inside a new Drive folder and download the folder, make a copy if you have
   ~40 GB free, or retry later).
2. Extract "Aetherfall-0.98.14.7z" with 7-Zip into a folder with enough free
   space (about 80 GB total during extraction).
3. Open "Aetherfall Hub.exe" (or "Aetherfall Setup.exe") inside the extracted
   folder and click "Update Repack" to update to the latest release. If Setup
   restarts after updating itself, click "Update Repack" again.

HOW TO PLAY
1. Open the "SERVER CONTROL" tab inside Aetherfall Setup.exe (or Aetherfall Hub.exe)
   and click "1. Start Database & Servers". Wait for the status dots on the left
   to turn green ("Database ready" and "LoginServer online").
2. Switch back to the main tab and click "PLAY" (which opens Aetherfall Launcher.exe).
3. Log in with any username and password to create your account automatically.
4. When finished playing, close Aion and click "Stop Database" on the Server Control tab.

IF SETUP SAYS THE FULL BASE IS REQUIRED
- An Aetherfall-Patch folder contains update files only. It cannot run by itself.
- Click "Use Existing Repack..." and select REPACK.json in your complete installed
  repack, or download Aetherfall-0.98.14.7z from https://aetherfall-website.vercel.app/download.
- Setup can restore its verified download tools automatically. You can also use
  "Use Local .7z..." to reuse a complete repack archive you already downloaded.
- Use "Change Folder..." to choose an empty destination. Existing installations,
  accounts and databases are kept; Setup will not unpack a base archive over them.

HOW TO UPDATE LATER (1 CLICK)
1. Open "Aetherfall Setup.exe" (or "Aetherfall Hub.exe" inside your repack folder)
   and click "Update Repack".
2. Setup updates itself first when needed. After it restarts, click Update Repack
   again. It checks installed files and downloads only required update chunks.
   Unchanged files and matching chunks of large files are reused. Verified
   downloads are cached for retry. No single download approaches GitHub's limit.
   Live progress shows download percentage, speed, remaining size, ETA and package
   counts. File checking, preparation, verification and installation have their
   own progress; completion details remain visible.
3. Your database, accounts, characters, companions, and settings are retained.
   Older installations can update directly. Existing offline patch ZIPs still work;
   new offline updates need the patch JSON manifest and its chunk ZIPs together.

OPEN SOURCE TOOLS
aria2 1.37.0: GNU GPL v2 or later; bundled original COPYING and OpenSSL notices.
https://github.com/aria2/aria2/releases/tag/release-1.37.0
https://github.com/aria2/aria2/archive/refs/tags/release-1.37.0.tar.gz
7-Zip 26.04: GNU LGPL; bundled original license/readme.
https://www.7-zip.org/ and https://github.com/ip7z/7zip/releases/tag/26.04
