# Sarpan map entry

Client half of the Sarpan restoration (map 600020000). The background, test
results and open work are in [SARPAN_RESTORATION.md](../../docs/SARPAN_RESTORATION.md).

The 4.8 client still ships `Levels/ldf4a`, but `WorldId.xml` in
`Data/World/World.pak` has no record for the map. Without it the client answers
a teleport to Sarpan with "The region data in this client is incomplete and the
game is shutting down".

`prepare.py` adds that one record and stages the archive outside the client:

```powershell
python client-mods/sarpan-restoration/prepare.py --client <Client> --output <new external folder>
```

The record copies map 600010000 with its PvP display flags off. It is not taken
from an official Sarpan record. Every other archive member keeps its exact
compressed bytes. `manifest.json` holds the hashes before and after. No live
files are written, and there is no installer.
