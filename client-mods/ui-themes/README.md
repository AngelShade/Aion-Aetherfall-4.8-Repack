# Extra Full HUD colour themes

Moonielite's [PR #9](https://github.com/AngelShade/Aion-Aetherfall-4.8-Repack/pull/9) contributes three colour palettes: **Pink & purple**, **Baby blue & pink**, and **Minimal black**. The pinned contributor script, `aion-ui-theme.py`, is retained byte-for-byte (`c53f02f0aa1511edd66950d57e0720c80bc90a57`). It was tested by its author on the 0.98.27 interface 1.3.11 under Linux.

The Aetherfall integration builds an isolated stage from the current themed interface; it does not run the donor's direct repack mutation commands on the original client. This keeps the existing stock themes, the Aion 2 look, Wardrobe, GraphicsMenu ownership, and player selection intact. The launcher's existing Full HUD theme switcher owns runtime selection; the new swatches extend that same chooser.

```powershell
python client-mods/ui-themes/prepare.py --client <original-client> --output <fresh-external-stage>
```

In the launcher, open **Mods → Aetherfall Interface → Full HUD**. Pick a colour and press **Play** with all clients closed. The five original colours stay available.

The stage includes the updated interface manifest, additive hash-named payloads, and a UI archive with switchable copies of the recoloured loose art, plus the dependent Companion artwork index and a receipt. It must be delivered through the guarded client transaction with a matching normal launcher build, not a direct live `apply`. A stage is not proof of installation or of in-game appearance. Existing native Core text colours are not changed by the donor palettes.
