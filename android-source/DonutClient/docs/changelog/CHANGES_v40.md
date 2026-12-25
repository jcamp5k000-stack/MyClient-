# v40 - new modules (ExtraModules.kt). Not compiled or tested in game.

Added (20): BunnyHop, AutoWalk, AutoRespawn, AutoDeny, AutoSell, AutoRepair, CommandHistory, QueueHelper, AntiVoid,
PacketInspector, AntiCrash, CrashDetection, DeathInventory, ItemValue, InventoryValue, SellHistory, ProfitTracker,
ProjectileTracker, CrystalRange, BedESP, SignESP.

Already in the client under another name, so not added again: SpawnerESP / SpawnerFinder (BlockEsp "Spawner" group),
PortalESP (BlockEsp "Portal frame"), TotemPopCounter (PopAlert + TotemCount), AutoReconnect (AutoRelog),
PacketMine (FastMine), ServerLagDetector (NetPulse), DesyncDetector (RubberbandAlert), EnemyHealth (TargetHud).

If the build fails in ExtraModules.kt: delete that module's `register(...)` line in `registerExtras()` and rebuild.
Plus everything from v39 (rtp fall fix, Clear Glass pack, FastCrystal break spam fix).
