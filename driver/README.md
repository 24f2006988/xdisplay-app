# Virtual display driver

XDisplay uses the open-source [Virtual Display Driver](https://github.com/VirtualDrivers/Virtual-Display-Driver)
(MttVDD, MIT licensed, Microsoft-signed) to give Windows a real extra monitor. The signed x64 driver
package is redistributed in `installer/redist/vdd/` and installed by the Windows installer.

| File | Purpose |
|---|---|
| `vdd_settings.xml` | The display modes the driver offers: common phone, tablet and foldable resolutions in landscape (16:9, 16:10, 5:3, 3:2, 7:5, 4:3, 18:9 to 21:9). Common tablet and phone sizes get 60, 90, 120 and 144 Hz; monitor and rarer sizes get 60 and 120 Hz. The installer copies it to `C:\VirtualDisplayDriver` and points the driver at it (`HKLM\SOFTWARE\MikeTheTech\VirtualDisplayDriver\VDDPATH`). |
| `enable_virtual_display.ps1` | For source checkouts: installs/restarts the driver and applies the mode list (run as administrator). |

The host attaches the monitor only while a device is connected, at the device's own resolution
when it is in the list (otherwise the closest shape), and detaches it afterwards. To add a
resolution, add one `<resolution>` entry per refresh rate (landscape, width >= height) and
reinstall or restart the driver.

**The driver offers no modes at all when the list holds more than 100 modes** (each
size/rate pair is one mode; tested on 2026-12-05: 99 and 100 work, 104 and above fail and the
tablet display cannot attach). Do not use `<g_refresh_rate>`: it multiplies every size.
`test_device_matrix_e2e` fails when the list goes over the limit.

The host can also manage the driver directly (administrator rights needed):

```powershell
xdisplay-host.exe --install-display-driver path\to\MttVDD.inf   # exit 0, or 3010 = restart needed
xdisplay-host.exe --query-display-driver                        # exit 0 when the device exists
xdisplay-host.exe --uninstall-display-driver
```
