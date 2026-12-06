@file:Depends("coreMindustry")
// 本地 JAR 导入（jar 放在 config/scripts/libs/ 目录）：
//   config/scripts/netopt.kts
//   config/scripts/libs/mdtx-netopt-1.1.0.jar
@file:Import("@libs/mdtx-netopt-1.1.0.jar", libraryByFile = true)
@file:Import("mindustryX.netopt.*", defaultImport = true)
// 远程 URL 导入示例（需 ScriptAgent 支持 URL 形式的 libraryByFile；#sha256 为完整性校验）：
// @file:Import("https://your-host.example/releases/mdtx-netopt-1.1.0.jar#sha256=52e79a87cb53d1fd827b24d4d578c2438391d34c55138e9ac0ead3b6ef4b89ac", libraryByFile = true)

package mindustryX.scripts

name = "MindustryX NetOpt (Native LZ4-HC + Bandwidth + V2 Mod)"

onEnable {
    NetOptPlugin.enable()
    logger.info(NetOptPlugin.status())
}

onDisable {
    NetOptPlugin.disable()
}

command("netopt", "管理 MindustryX 网络优化与 V2 协同协议（支持热重载）") {
    usage = "[status | mode <full|lossless|v2only|off>]"
    permission = "mdtx.netopt.admin"
    body {
        when (arg.getOrNull(0)?.lowercase()) {
            null, "status" -> reply("[accent]${NetOptPlugin.status()}".with())
            "mode" -> {
                val target = arg.getOrNull(1)
                    ?: returnReply("[scarlet]用法: /netopt mode <full|lossless|v2only|off>".with())
                try {
                    NetOptPlugin.setMode(target)
                    reply("[green]NetOpt 模式已热切换为: $target\n[lightgray]${NetOptPlugin.status()}".with())
                } catch (e: IllegalArgumentException) {
                    reply("[scarlet]${e.message}".with())
                }
            }
            else -> reply("[scarlet]用法: /netopt [status | mode <full|lossless|v2only|off>]".with())
        }
    }
}
