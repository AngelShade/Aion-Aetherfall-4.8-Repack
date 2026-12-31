# Classic Login Sky — Moonie contribution

[PR #10](https://github.com/AngelShade/Aion-Aetherfall-4.8-Repack/pull/10) supplied `aion-login-sky.py`, retained byte-for-byte. The screenshot target uses the original Classic v8 framing and purple sky. Do **not** substitute the later golden-hour v10 scene, change the contributor's sky parameters or reinterpret the design.

Run the maintained staging entry point with the exact archived 0.98.28 v8 scene and the local classic skybox source:

```text
python client-mods/login-sky/prepare.py --baseline <v8-stage> --classic <local-classic-skybox> --output <fresh-external-stage>
```

The wrapper hash-checks both baseline files, invokes the unchanged contributor script with its classic preset and default flare setting, checks the contributor's output hashes, then enables `Render_SkyCloud` in `leveldata.xml` for the 4.8 renderer. It checks the donor mission and all other members for byte equality and emits an installation receipt for the two changed scene files and four DDS textures. The unchanged scene companions, login audio, UI, and other features remain in place. Do not run the contributor's raw apply command against the live Windows client; it is retained for provenance and executed on isolated copies only. Stage output is not proof of installation or in-game visual acceptance.
