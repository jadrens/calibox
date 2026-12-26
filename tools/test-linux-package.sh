#!/bin/sh
# Installs a package from /dist in a container, starts the app and saves a screenshot in /shots.
set -ex
format=$1
if command -v apt-get > /dev/null; then
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -q
  apt-get install -qy --no-install-recommends xvfb dbus dbus-x11 imagemagick procps ca-certificates fonts-noto-cjk > /dev/null
  if [ "$format" = deb ]; then
    apt-get install -qy --no-install-recommends /dist/*.deb > /dev/null
  else
    apt-get install -qy --no-install-recommends libgl1 libegl1 libgles2 libgbm1 libfontconfig1 libfribidi0 libharfbuzz0b libthai0 shared-mime-info > /dev/null
  fi
elif command -v dnf > /dev/null; then
  dnf install -qy xorg-x11-server-Xvfb dbus-daemon ImageMagick procps-ng util-linux google-noto-sans-cjk-fonts
  dnf install -qy /dist/*.rpm
else
  zypper -qn install --no-recommends xorg-x11-server-Xvfb dbus-1 dbus-1-daemon ImageMagick procps util-linux shadow google-noto-sans-sc-fonts
  zypper -qn install --no-recommends --allow-unsigned-rpm /dist/*.rpm
fi

if [ "$format" = AppImage ]; then
  install -m 755 /dist/*.AppImage /usr/local/bin/calibox-desktop
  export APPIMAGE_EXTRACT_AND_RUN=1
else
  /usr/lib/calibox/calibox-core -V
  mkdir /tmp/rules
  /usr/lib/calibox/calibox-core --check -d /tmp/rules -c /tools/rules.yaml
  [ -s /tmp/rules/geosite.dat ]
  if ldd /usr/bin/calibox-desktop | grep 'not found'; then exit 1; fi
fi

useradd -m tester
Xvfb :9 -screen 0 1280x860x24 &
sleep 2
su tester -c 'DISPLAY=:9 LANG=C.UTF-8 dbus-run-session -- calibox-desktop > /tmp/app.log 2>&1' &
sleep 25
DISPLAY=:9 import -window root "/shots/$format.png" || DISPLAY=:9 magick import -window root "/shots/$format.png"
cat /tmp/app.log
pgrep -u tester -f calibox-desktop
# An empty screen has one color.
[ "$(identify -format %k "/shots/$format.png")" -gt 50 ]
