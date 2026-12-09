param(
    [ValidateSet("show", "hide")]
    [string]$Mode = "show",
    [string]$Device = "192.168.0.135:5555"
)

adb connect $Device | Out-Null
if ($Mode -eq "show") {
    adb -s $Device shell "appops set com.alibaba.ailabs.genie.smartapp SYSTEM_ALERT_WINDOW allow; am force-stop com.alibaba.ailabs.genie.smartapp"
    Write-Host "Hejiaqin overlay enabled. Wait 3-5 seconds for the QR screen to appear."
} else {
    adb -s $Device shell "appops set com.alibaba.ailabs.genie.smartapp SYSTEM_ALERT_WINDOW deny; am force-stop com.alibaba.ailabs.genie.smartapp; am start -n com.capable.geniehome/.MainActivity"
    Write-Host "Hejiaqin overlay hidden and returned to GenieHome."
}
