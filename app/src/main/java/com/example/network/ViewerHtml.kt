package com.example.network

/**
 * Zero-config pure-HTML5 viewer and PIN gate served at http://<phone-ip>:<port>/.
 * Pure black canvas, aspect-ratio preserved full-screen feed, no scrollbars,
 * and automatic silent reconnection if Wi-Fi blips.
 */
object ViewerHtml {

    fun buildPinGate(errorMessage: String = ""): String {
        val safeErr = errorMessage
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val errBlock = if (safeErr.isNotBlank()) {
            """<p id="err">$safeErr</p>"""
        } else ""
        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>My Cast Local · Enter PIN</title>
              <style>
                * { box-sizing: border-box; margin: 0; padding: 0; }
                html, body {
                  width: 100%; height: 100%;
                  background: #090d12; color: #f1f5f9;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  display: flex; align-items: center; justify-content: center;
                }
                .card {
                  width: min(92vw, 380px);
                  background: #111822;
                  border: 1px solid #223044;
                  border-radius: 24px;
                  padding: 28px 24px;
                  text-align: center;
                }
                h1 { font-size: 22px; margin-bottom: 8px; }
                p { font-size: 14px; color: #94a3b8; margin-bottom: 18px; }
                #err { color: #f87171; font-size: 13px; margin-top: 10px; margin-bottom: 0; }
                input {
                  width: 100%;
                  padding: 14px 16px;
                  border-radius: 14px;
                  border: 1px solid #2d3e56;
                  background: #090d12;
                  color: #2dd4bf;
                  font-size: 26px;
                  letter-spacing: 0.4em;
                  text-align: center;
                  font-family: monospace;
                  outline: none;
                }
                input:focus { border-color: #2dd4bf; }
                button {
                  margin-top: 14px;
                  width: 100%;
                  min-height: 52px;
                  border: 0;
                  border-radius: 14px;
                  background: #2dd4bf;
                  color: #062825;
                  font-size: 16px;
                  font-weight: 700;
                  cursor: pointer;
                }
              </style>
            </head>
            <body>
              <form class="card" method="GET" action="/">
                <h1>My Cast Local</h1>
                <p>Enter the 4-digit Access PIN shown on the phone.</p>
                <input name="pin" type="tel" inputmode="numeric" maxlength="6" autocomplete="off" autofocus placeholder="0000" required />
                <button type="submit">Connect</button>
                $errBlock
              </form>
            </body>
            </html>
        """.trimIndent()
    }

    fun buildViewer(): String = """
        <!DOCTYPE html>
        <html lang="en">
        <head>
          <meta charset="UTF-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
          <title>My Cast Local</title>
          <style>
            * { box-sizing: border-box; margin: 0; padding: 0; }
            html, body {
              width: 100%;
              height: 100%;
              background: #000000;
              overflow: hidden;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              -webkit-user-select: none;
              user-select: none;
            }
            #stage {
              position: fixed;
              inset: 0;
              display: flex;
              align-items: center;
              justify-content: center;
              background: #000000;
            }
            #stream {
              width: 100%;
              height: 100%;
              object-fit: contain;
              display: block;
              background: #000000;
            }
            #badge {
              position: fixed;
              left: 20px;
              bottom: 20px;
              padding: 8px 14px;
              border-radius: 999px;
              background: rgba(15, 23, 34, 0.82);
              border: 1px solid rgba(45, 212, 191, 0.25);
              color: #e2e8f0;
              font-size: 14px;
              letter-spacing: 0.02em;
              display: flex;
              align-items: center;
              gap: 8px;
              transition: opacity 0.4s ease;
              pointer-events: none;
            }
            #badge.hidden { opacity: 0; }
            #dot {
              width: 8px;
              height: 8px;
              border-radius: 50%;
              background: #fbbf24;
            }
            #dot.live { background: #2dd4bf; }
          </style>
        </head>
        <body>
          <div id="stage">
            <img id="stream" alt="CastLocal Live Screen" src="/stream.mjpg" />
          </div>
          <div id="badge">
            <span id="dot"></span>
            <span id="status">Connecting to phone…</span>
          </div>
          <script>
            (function () {
              // Remove PIN query parameter from address bar after cookie session is issued.
              if (window.location.search.indexOf('pin=') !== -1 && window.history.replaceState) {
                window.history.replaceState({}, document.title, '/');
              }

              var img = document.getElementById('stream');
              var badge = document.getElementById('badge');
              var dot = document.getElementById('dot');
              var status = document.getElementById('status');
              var retryTimer = null;
              var hideTimer = null;
              var lastLoad = Date.now();
              var isLive = false;

              function showBadge(text, live) {
                status.textContent = text;
                dot.className = live ? 'live' : '';
                badge.className = '';
                clearTimeout(hideTimer);
                if (live) {
                  hideTimer = setTimeout(function () {
                    badge.className = 'hidden';
                  }, 2500);
                }
              }

              function reconnect() {
                clearTimeout(retryTimer);
                isLive = false;
                showBadge('Reconnecting…', false);
                retryTimer = setTimeout(function () {
                  img.src = '/stream.mjpg?t=' + Date.now();
                }, 1200);
              }

              img.addEventListener('load', function () {
                lastLoad = Date.now();
                if (!isLive) {
                  isLive = true;
                  showBadge('Live', true);
                }
              });

              img.addEventListener('error', reconnect);

              document.addEventListener('click', function () {
                if (!document.fullscreenElement && document.documentElement.requestFullscreen) {
                  document.documentElement.requestFullscreen().catch(function () {});
                }
              });

              setInterval(function () {
                if (Date.now() - lastLoad > 12000) {
                  fetch('/status?t=' + Date.now(), { cache: 'no-store' })
                    .then(function (r) {
                      if (r.status === 401) { window.location.href = '/'; return; }
                      if (!r.ok) reconnect();
                    })
                    .catch(reconnect);
                }
              }, 4000);
            })();
          </script>
        </body>
        </html>
    """.trimIndent()
}
