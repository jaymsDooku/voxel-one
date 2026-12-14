# Alpine runtime integration plan

1. Add an opt-in `--terrain-version 4` creation option to the client and dedicated server. Keep the default at 3. Existing saves and remote sessions supply their own seed and generator. Reuse the version fields already in save files and the handshake.
2. Derive streaming, collision, sky completeness and retention bounds from each world's ceiling. Keep two headroom chunks. Preserve the old playable ceiling and validation in older worlds. Use a moving window for local lighting where needed.
3. Check high-altitude placement, save and reload, asynchronous chunk attachment, sky paths and legacy compatibility. Run focused tests before submitting for independent review.
