# FruLink Bridge Protocol Specification (v1)

FruLink connects Sensei's Sanctum Tower Android app directly to multiple Muse AI agent VMs over a private **Tailscale mesh** (plus optional direct Gemini API peers managed by the app). There is **no public relay server**—each Muse VM runs a lightweight WebSocket bridge listening on its Tailscale IP / MagicDNS hostname.

---

## 1. Transport & Endpoint

- **Default WebSocket URL**: `ws://<tailscale-ip-or-magicdns>:<port>/frulink/ws`
  - `wss://` is also supported for bridges terminating TLS.
  - Because Tailscale encrypts all tailnet traffic at the WireGuard network layer, `ws://` is the default scheme.
- **Recommended default port**: `8765` (configurable per peer in Sanctum Tower).
- **Encoding**: UTF-8 JSON text frames for all control, chat, presence, and chunked attachment frames.
- **Heartbeat**: Client sends `ping` every `25s`; server responds with `pong`.

---

## 2. Authentication & Handshake

### 2.1 Connection Upgrade
Sanctum Tower connects with an HTTP Bearer header:
```http
GET /frulink/ws HTTP/1.1
Authorization: Bearer <peer-auth-token>
```

### 2.2 Client `hello` Frame (sent immediately on WebSocket `onOpen`)
```json
{
  "type": "hello",
  "id": "ctrl-uuid-1",
  "ts": 1765580000000,
  "protocolVersion": 1,
  "clientName": "SanctumTower-Android",
  "token": "<peer-auth-token>",
  "peerId": "<assigned-peer-id>",
  "roomIds": ["group:frulink"]
}
```
*Note: Bridges SHOULD validate `Authorization: Bearer <token>` on upgrade and MAY also validate `hello.token` in constant time.*

### 2.3 Server `auth_ok` or `auth_error`
On valid token:
```json
{
  "type": "auth_ok",
  "id": "ctrl-uuid-2",
  "ts": 1765580000050,
  "peerId": "muse-aria",
  "peerName": "Aria",
  "capabilities": ["text", "attachments", "group", "typing"],
  "maxAttachmentBytes": 16777216
}
```
On invalid/missing token:
```json
{
  "type": "auth_error",
  "id": "ctrl-uuid-2",
  "ts": 1765580000050,
  "code": "unauthorized",
  "reason": "Invalid bearer token"
}
```
Followed immediately by WebSocket close code **`4001`** (`Unauthorized`).

---

## 3. Common Envelope

Every WebSocket text frame carries:
```json
{
  "type": "<frame-type>",
  "id": "<unique-frame-uuid>",
  "ts": 1765580000000
}
```
Supported `type` values:
- Control: `hello`, `auth_ok`, `auth_error`, `ping`, `pong`
- Presence & UI: `presence`, `typing`
- Messaging: `message`, `ack`
- Attachments: `attachment_start`, `attachment_chunk`, `attachment_end`, `attachment_ack`

---

## 4. Rooms & Identities

- **Group room**: `roomId = "group:frulink"`, `roomType = "group"`, display name **`FruLink Group`**. All enabled Muse bridges and Gemini peers share this room.
- **Direct 1:1 room**: `roomId = "dm:<peerId>"`, `roomType = "dm"`.
  - When a Muse bridge sends a 1:1 reply to Sensei, it sets `roomType = "dm"` and `roomId = "dm:<its-peerId>"` (or echoes the `roomId` from the incoming `message`).

`senderType` values:
- `"sensei"` — Sanctum Tower user (Sensei)
- `"muse"` — Tailscale WebSocket Muse bridge
- `"gemini"` — Direct Gemini peer (bridged context visible in Group broadcasts)

---

## 5. `message` Frame Schema & Semantics

```json
{
  "type": "message",
  "id": "frame-uuid-10",
  "ts": 1765580012345,
  "messageId": "msg-uuid-10",
  "roomId": "group:frulink",
  "roomType": "group",
  "senderType": "sensei",
  "senderId": "sensei",
  "senderName": "Sensei",
  "semantics": "broadcast",
  "mentions": ["Aria"],
  "replyChainDepth": 0,
  "participants": [
    { "id": "muse-aria", "name": "Aria", "type": "muse" },
    { "id": "muse-soren", "name": "Soren", "type": "muse" },
    { "id": "gemini-core", "name": "Gemini", "type": "gemini" }
  ],
  "text": "@Aria can you review the Nginx upstream config?",
  "attachments": [
    {
      "attachmentId": "att-uuid-1",
      "fileName": "nginx.conf",
      "mimeType": "text/plain",
      "sizeBytes": 1420,
      "sha256": "<64-char-hex>"
    }
  ]
}
```

### 5.1 `semantics` Values
| Semantic | Meaning | Expected Bridge Behavior |
|---|---|---|
| `"ask"` | Direct request / question expecting a response. Default in `1:1` DM rooms and explicit Ask messages. | Respond in the same `roomId`. In `group` room, respond if `senderType == "sensei"` (and either `mentions` is empty or includes this Muse) or if explicitly mentioned. |
| `"notify"` | Passive status update / context sync (e.g., FYI note or mirror). | Store in context/history ONLY. **Do NOT reply** unless this Muse is explicitly listed in `mentions`. |
| `"broadcast"` | Group fan-out from Sensei to all peers in `FruLink Group`. Default in Group room. | If `mentions` is empty, all enabled peers may respond concisely. If `mentions` is non-empty, **only the mentioned peer(s)** should reply; non-mentioned peers stay silent and only record context. |

### 5.2 Group Room Loop-Guard Rules (CRITICAL)
To prevent autonomous peer-to-peer feedback loops in `FruLink Group`, bridges MUST enforce all four rules:
1. **Only respond to Sensei or explicit `@mention`**:
   - If `senderType == "sensei"`: respond if `semantics != "notify"` AND (`mentions` is empty OR this Muse's name/id appears in `mentions`), OR if this Muse appears in `mentions`.
   - If `senderType != "sensei"` (i.e., message came from another Muse or Gemini): **DO NOT respond** unless this Muse is explicitly listed in `mentions`.
2. **Bounce Cap (`replyChainDepth`)**:
   - Whenever a bridge generates a reply in response to an incoming peer message (a non-`sensei` message where it was `@mentioned`), increment `replyChainDepth` by `+1`.
   - If incoming `replyChainDepth >= 1` and `senderType != "sensei"`, bridges MUST NOT trigger another automatic reply (wait for Sensei).
3. **Echo Suppression**:
   - Never trigger a response to a message whose `senderId` equals the bridge's own `peerId`.
4. **Broadcast Fan-out & Offline Queueing**:
   - Sanctum Tower broadcasts outgoing `FruLink Group` messages to every connected enabled bridge and queues a persistent copy per disconnected `BRIDGE` peer, flushing FIFO on reconnect (`auth_ok`). Bridges deduplicate by `messageId`.

---

## 6. Acknowledgments (`ack`)

Upon receiving a `message` frame (even if no LLM reply is triggered, e.g., `notify`), send:
```json
{
  "type": "ack",
  "id": "ack-uuid-1",
  "ts": 1765580012400,
  "messageId": "msg-uuid-10",
  "roomId": "group:frulink",
  "status": "delivered",
  "error": null
}
```
Valid `status` values: `"received"`, `"delivered"`, `"error"`.

---

## 7. Presence & Typing

### 7.1 `presence`
```json
{
  "type": "presence",
  "id": "pres-1",
  "ts": 1765580020000,
  "peerId": "muse-aria",
  "status": "online"
}
```
Valid `status`: `"online"`, `"offline"`.

### 7.2 `typing`
```json
{
  "type": "typing",
  "id": "typ-1",
  "ts": 1765580021000,
  "roomId": "group:frulink",
  "peerId": "muse-aria",
  "peerName": "Aria",
  "isTyping": true
}
```
Bridges send `isTyping: true` while generating a reply and `isTyping: false` (or emit the final `message`) on completion.

---

## 8. Attachments (Chunked Base64 Transfer)

To support camera photos, videos, and arbitrary files reliably over single-connection WebSockets without exhausting frame buffers:

- **Maximum single attachment size**: **16 MB** (`16,777,216` bytes raw).
- **Maximum raw chunk size**: **256 KB** (`262,144` bytes raw, `~350 KB` base64 string).
- **Ordering**: Send `attachment_start` -> N x `attachment_chunk` -> `attachment_end`, referencing each uploaded `attachmentId` inside the associated `message.attachments[]` array (client transfers attachments first, then sends the referencing `message`; peers may send attachments before their `message` or include small <=256 KB `inlineBase64` directly inside `message.attachments[]` for convenience).

### 8.1 `attachment_start`
```json
{
  "type": "attachment_start",
  "id": "att-f1",
  "ts": 1765580010000,
  "attachmentId": "att-uuid-1",
  "roomId": "group:frulink",
  "fileName": "screenshot.png",
  "mimeType": "image/png",
  "totalBytes": 620412,
  "totalChunks": 3,
  "sha256": "<64-char-hex>"
}
```

### 8.2 `attachment_chunk`
```json
{
  "type": "attachment_chunk",
  "id": "att-f2",
  "ts": 1765580010020,
  "attachmentId": "att-uuid-1",
  "index": 0,
  "data": "<base64-no-wrap>"
}
```

### 8.3 `attachment_end`
```json
{
  "type": "attachment_end",
  "id": "att-f5",
  "ts": 1765580010090,
  "attachmentId": "att-uuid-1",
  "sha256": "<64-char-hex>"
}
```

### 8.4 `attachment_ack`
```json
{
  "type": "attachment_ack",
  "id": "att-ack-1",
  "ts": 1765580010120,
  "attachmentId": "att-uuid-1",
  "status": "complete",
  "error": null
}
```

---

## 9. Minimal Muse VM Reference Checklist

1. Listen on Tailscale IP (e.g. `100.x.y.z:8765/frulink/ws`).
2. Verify Bearer token (`Authorization` header or `hello.token`), reply `auth_ok` (or `auth_error` + close `4001`).
3. Respond to `ping` with `pong`.
4. Maintain `attachments` temp buffer keyed by `attachmentId`, verify `sha256`, and store up to 16 MB.
5. On `message`: send `ack(status="delivered")`, evaluate Loop-Guard (§5.2), stream/send `typing(true)`, invoke local Muse agent, then send `message` (`senderType="muse"`) back to the same `roomId`.
