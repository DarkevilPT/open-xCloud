# Architecture

## Shape of the app

```
Microsoft device-code auth ──► Xbox Live user token ──► XSTS ──► xCloud login (gsToken + region)
                                                                          │
cloud catalogue ──────────────────────────────────────────────► library ◄─┘
                                                                  │
                                                          Play ──►│
                                                                  ▼
                       WebRTC session: offer/answer + ICE ──► video (SurfaceView, MediaCodec)
                                                          └► input DataChannel (binary)
```

## Why native instead of a WebView

A browser shell has to run Chromium: on a 2 GB device that is roughly half a gigabyte of RAM, a
busy CPU, and a `<video>` element that cannot ask the decoder for its low-latency mode. Speaking
WebRTC directly lets the app hand the stream to `MediaCodec` with `KEY_LOW_LATENCY` set, keep the
frame queue short, and skip the extra GPU copy a browser compositor costs.

It also fixes input: Android's WebView does not implement the Gamepad API, so a controller connected
to the device never reaches a hosted web page. A native client reads `KeyEvent` and `MotionEvent`
and writes the same binary packets the official clients use.

## Layers

- `auth` — Microsoft OAuth device-code flow, silent refresh, Xbox Live/XSTS exchange, xCloud login
  and region selection.
- `api` — catalogue hydration, paging, search; the session endpoints used to start and stop a
  stream.
- `webrtc` — peer connection setup, SDP munging for Xbox's expectations, a hardware decoder factory
  with low-latency options, and stats collection for the HUD.
- `input` — mapping Android buttons and axes onto xCloud's packed input frame, deadzone handling,
  rumble.
- `ui` — sign-in, library (covers, search, filters, favourites), and the stream screen with its
  in-stream overlay.

## Failure handling

- Sign-in errors surface in the panel with a retry; expired codes request a new one.
- A stream that loses its peer connection tears down cleanly and returns to the library.
- The library is paged and cached, so a failed page does not blank the screen.
