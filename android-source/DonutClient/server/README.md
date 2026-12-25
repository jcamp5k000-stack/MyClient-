# Donut Client key server

Tiny server (no dependencies, Node 18+) that lets the owner see which keys are **online right now**, when each was
last used, and **revoke / restore** a key. Without it the key system still works offline exactly as before.

## How it works
- Every ~45 s each app sends its key to `/api/heartbeat`. The server checks the key's signature with the same
  public key that is inside the app, so made-up keys are rejected, then records the phone, version and whether it is in a game.
- Your phone manages the server by **signing each request with your private key** (the one you pasted under
  "Make keys"). There is no admin password or token to leak.
- If the server says a key is revoked, that phone locks immediately (menu closes, relay stops, back to the key screen)
  and stays locked even offline. If the server is unreachable, nothing changes for anyone (it fails open).

## Deploy on Render (free)
1. Put this `server` folder in your GitHub repo.
2. render.com -> New -> **Web Service** -> pick the repo.
   Root Directory = the folder that contains `server.js`. Runtime **Node**. Start command `node server.js`. Instance type **Free**.
3. When it is live, copy its address (like `https://jc-keys.onrender.com`).
4. In the app project open `app/src/main/kotlin/dev/myclient/app/Online.kt` and set
   `const val SERVER_URL = "https://jc-keys.onrender.com"` (must be https). Rebuild the APK.
5. On your phone: Keys (owner) page -> make sure your private key is pasted. The live list appears.

Free Render sleeps when nobody uses it (the first heartbeat wakes it, ~30-60 s) and its disk is wiped on every
restart/redeploy, which would forget revocations. Fixes: use a host with a persistent disk (a small VPS with
`docker run -v jcdata:/data -p 8080:8080 ...`, Fly.io with a volume, Render paid disk), **or** copy the `id` shown
under each revoked key in the app into the `REVOKED_IDS` environment variable (comma separated), which survives restarts.

## Settings (environment variables, all optional)
| name | meaning | default |
|---|---|---|
| `PORT` | port to listen on | 8080 |
| `DATA_FILE` | where the JSON data is kept | `./data.json` |
| `ONLINE_SECONDS` | a phone counts as online if seen within this time | 120 |
| `REVOKED_IDS` | key ids that are always revoked (backup list) | empty |
| `PUBLIC_KEY` | only if you ever replace the signing key (base64 X.509) | the one in `License.kt` |

## API (for reference)
- `POST /api/heartbeat` `{key, device, version, playing}` -> `{ok, revoked, message}`
- `GET /api/admin/keys`, `POST /api/admin/revoke {id, revoked}`: need `X-Ts` (ms) and `X-Sig` (base64url ECDSA signature of
  `ts\nMETHOD\npath\nbody`) from the owner private key; each signature works once, within 60 s.
- The owner key can never be revoked.
