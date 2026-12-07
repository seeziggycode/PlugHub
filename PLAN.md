# PlugHub plan

Build order followed: core + data + UI with the demo driver → Shelly, Tasmota → Kasa/Tapo → Tuya → Sonoff, WeMo, ESPHome, Generic → provisioning → widget and tile.

1. `:core` (pure JVM): models, `PlugDriver` + capability interfaces, per-device command runner, discovery coordinator (mDNS, SSDP, UDP listeners, gentle /24 sweep of 6668, 9999, 80, 8081, 49153), and one driver per brand. Unit tests with known vectors and simulated devices.
2. `:app`: Room (devices, scenes, schedules), DataStore settings, Tink-encrypted secrets, `DeviceController` (state, optimistic toggles, polling/push, relocation), schedules (on-plug or phone-run), Compose UI, Glance widget, Quick Settings tile.
3. `:provisioning`: AP-mode Wi-Fi setup for Shelly, Tasmota and legacy Kasa.
4. CI: GitHub Actions runs `:core:test`, `assembleDebug`, `testDebugUnitTest` and `lintDebug` and uploads the APK.

## File tree

```
app/src/main/java/com/plughub/app/MainActivity.kt
app/src/main/java/com/plughub/app/PlugHubApp.kt
app/src/main/java/com/plughub/app/control/DeviceController.kt
app/src/main/java/com/plughub/app/control/Scenes.kt
app/src/main/java/com/plughub/app/data/DeviceRepository.kt
app/src/main/java/com/plughub/app/data/Entities.kt
app/src/main/java/com/plughub/app/data/ScheduleRepository.kt
app/src/main/java/com/plughub/app/data/SecretBox.kt
app/src/main/java/com/plughub/app/data/SettingsRepository.kt
app/src/main/java/com/plughub/app/di/AppModule.kt
app/src/main/java/com/plughub/app/diagnostics/DiagnosticsLog.kt
app/src/main/java/com/plughub/app/discovery/AndroidDiscovery.kt
app/src/main/java/com/plughub/app/schedule/AppScheduler.kt
app/src/main/java/com/plughub/app/schedule/Receivers.kt
app/src/main/java/com/plughub/app/tile/FavoritesTileService.kt
app/src/main/java/com/plughub/app/ui/PlugHubRoot.kt
app/src/main/java/com/plughub/app/ui/components/DeviceCard.kt
app/src/main/java/com/plughub/app/ui/components/Permissions.kt
app/src/main/java/com/plughub/app/ui/components/PowerChart.kt
app/src/main/java/com/plughub/app/ui/components/Visuals.kt
app/src/main/java/com/plughub/app/ui/screens/CredentialsScreen.kt
app/src/main/java/com/plughub/app/ui/screens/DeviceScreen.kt
app/src/main/java/com/plughub/app/ui/screens/DeviceViewModel.kt
app/src/main/java/com/plughub/app/ui/screens/DiagnosticsScreen.kt
app/src/main/java/com/plughub/app/ui/screens/DiscoverScreen.kt
app/src/main/java/com/plughub/app/ui/screens/GenericHttpScreen.kt
app/src/main/java/com/plughub/app/ui/screens/HomeScreen.kt
app/src/main/java/com/plughub/app/ui/screens/ManualAddScreen.kt
app/src/main/java/com/plughub/app/ui/screens/OnboardingScreen.kt
app/src/main/java/com/plughub/app/ui/screens/ProvisionScreen.kt
app/src/main/java/com/plughub/app/ui/screens/ScenesScreen.kt
app/src/main/java/com/plughub/app/ui/screens/ScreenParts.kt
app/src/main/java/com/plughub/app/ui/screens/SettingsScreen.kt
app/src/main/java/com/plughub/app/ui/screens/TuyaGuideScreen.kt
app/src/main/java/com/plughub/app/ui/screens/TuyaKeysScreen.kt
app/src/main/java/com/plughub/app/ui/theme/Theme.kt
app/src/main/java/com/plughub/app/widget/FavoritesWidget.kt
app/src/test/java/com/plughub/app/AppLogicTest.kt
core/src/main/kotlin/com/plughub/core/control/CommandRunner.kt
core/src/main/kotlin/com/plughub/core/discovery/DiscoveryCoordinator.kt
core/src/main/kotlin/com/plughub/core/driver/DiscoveryEnv.kt
core/src/main/kotlin/com/plughub/core/driver/DriverRegistry.kt
core/src/main/kotlin/com/plughub/core/driver/PlugDriver.kt
core/src/main/kotlin/com/plughub/core/driver/PlugException.kt
core/src/main/kotlin/com/plughub/core/model/Brand.kt
core/src/main/kotlin/com/plughub/core/model/Device.kt
core/src/main/kotlin/com/plughub/core/net/DigestAuthenticator.kt
core/src/main/kotlin/com/plughub/core/net/Http.kt
core/src/main/kotlin/com/plughub/core/net/Ssdp.kt
core/src/main/kotlin/com/plughub/core/net/SubnetInfo.kt
core/src/main/kotlin/com/plughub/core/net/Tcp.kt
core/src/main/kotlin/com/plughub/core/net/Udp.kt
core/src/main/kotlin/com/plughub/core/protocol/JsonExt.kt
core/src/main/kotlin/com/plughub/core/protocol/demo/DemoDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/esphome/EspHomeDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/generic/GenericHttpDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/kasa/KasaDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/kasa/KasaXor.kt
core/src/main/kotlin/com/plughub/core/protocol/kasa/Klap.kt
core/src/main/kotlin/com/plughub/core/protocol/matter/MatterDetector.kt
core/src/main/kotlin/com/plughub/core/protocol/shelly/ShellyDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/sonoff/SonoffDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/tasmota/TasmotaDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaCloud.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaCrypto.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaDiscoveryCodec.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaDps.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaDriver.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaFrame.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaImport.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaProtocol.kt
core/src/main/kotlin/com/plughub/core/protocol/tuya/TuyaSession.kt
core/src/main/kotlin/com/plughub/core/protocol/wemo/WemoDriver.kt
core/src/main/kotlin/com/plughub/core/util/Bytes.kt
core/src/main/kotlin/com/plughub/core/util/ProtocolLog.kt
core/src/test/kotlin/com/plughub/core/control/CommandRunnerTest.kt
core/src/test/kotlin/com/plughub/core/discovery/DiscoveryTest.kt
core/src/test/kotlin/com/plughub/core/net/NetTest.kt
core/src/test/kotlin/com/plughub/core/protocol/http/HttpDriversTest.kt
core/src/test/kotlin/com/plughub/core/protocol/kasa/KasaDriverTest.kt
core/src/test/kotlin/com/plughub/core/protocol/kasa/KasaProtocolTest.kt
core/src/test/kotlin/com/plughub/core/protocol/kasa/KasaVectors.kt
core/src/test/kotlin/com/plughub/core/protocol/tuya/FakeTuyaDevice.kt
core/src/test/kotlin/com/plughub/core/protocol/tuya/TuyaDriverTest.kt
core/src/test/kotlin/com/plughub/core/protocol/tuya/TuyaImportTest.kt
core/src/test/kotlin/com/plughub/core/protocol/tuya/TuyaProtocolTest.kt
core/src/test/kotlin/com/plughub/core/protocol/tuya/TuyaVectors.kt
provisioning/src/main/java/com/plughub/provisioning/Provisioning.kt
```
