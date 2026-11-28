# Box screen size

`box-screen.sh` changes the screen size of the whole Android TV box, not only OpenWave TV.
An ordinary app is not allowed to do this, so the script runs on a computer and uses adb.

## Set up

1. On the box, turn on Developer options (Settings > System > About, press the build number
   seven times), then turn on USB or network debugging. Menu names differ between boxes.
2. Connect: `./box-screen.sh connect 192.168.1.50` and accept the prompt on the TV.

If adb is not on your PATH: `export ADB=/path/to/platform-tools/adb`

## Use

    ./box-screen.sh show
    ./box-screen.sh sides 48         # 48 px bar on the left and on the right
    ./box-screen.sh topbottom 27     # 27 px bar on the top and on the bottom
    ./box-screen.sh res 1600x900     # lower system resolution, still full screen
    ./box-screen.sh reset

Each change is undone after 15 seconds unless you type `y`. A kept change stays until `reset`.
If the connection drops before the undo runs, reconnect and run `reset`.

## Limits

* Bars come in equal pairs, and only one pair at a time: left and right, or top and bottom.
  A second command replaces the first.
* The four edges can't be moved one by one. Android 11 removed `wm overscan`, which did that.
* `res` with the screen's own shape (16:9) still fills the screen; it does not add a border.
  `wm scaling off` added no border in testing either.
* If your TV cuts off the edges on all four sides, look first for the TV's own picture size
  setting (often called Just Scan, Screen Fit or 1:1).
* Tested only on the Android TV 14 emulator, not on a real box. Some boxes may treat video
  differently from menus.
