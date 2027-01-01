# A real Chromium on a real (virtual) screen with a window manager, for keys that go through the BROWSER first: qol/test_fullscreen_keys.py
FROM debian:trixie-slim
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends chromium xvfb xdotool i3-wm python3-minimal >/dev/null 2>&1 && mkdir -p /root/.config/i3 && echo 'font pango:monospace 8' > /root/.config/i3/config
CMD ["bash", "-c", "Xvfb :9 -screen 0 1280x800x24 & sleep 1; DISPLAY=:9 i3 & wait"]
