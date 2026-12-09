package com.qqmusicbox.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.qqmusicbox.ServerConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/**
 * {@code /qqmusic ...} — no permission checks on purpose: this mod is meant for a private
 * two-player world, everyone who can type the command is allowed to use it.
 */
public final class QqCommand {

    private QqCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("qqmusic")
                .executes(ctx -> {
                    help(ctx.getSource());
                    return 1;
                })
                .then(Commands.literal("login")
                        .executes(ctx -> loginWx(ctx.getSource()))
                        .then(Commands.literal("wx")
                                .executes(ctx -> loginWx(ctx.getSource())))
                        .then(Commands.literal("app")
                                .executes(ctx -> loginApp(ctx.getSource())))
                        .then(Commands.literal("qq")
                                .executes(ctx -> loginQq(ctx.getSource())))
                        .then(Commands.literal("file")
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    MusicServer.loginFromFile(p);
                                    return 1;
                                }))
                        .then(Commands.literal("cookie")
                                .then(Commands.argument("cookie", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            ServerPlayer p = player(ctx.getSource());
                                            if (p == null) return 0;
                                            MusicServer.loginWithCookie(p, StringArgumentType.getString(ctx, "cookie"));
                                            return 1;
                                        }))))
                .then(Commands.literal("logout")
                        .executes(ctx -> {
                            MusicServer.logout();
                            say(ctx.getSource(), "已退出登录", ChatFormatting.GRAY);
                            return 1;
                        }))
                .then(Commands.literal("search")
                        .then(Commands.argument("keyword", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    MusicServer.search(p, StringArgumentType.getString(ctx, "keyword"));
                                    return 1;
                                })))
                .then(Commands.literal("fav")
                        .executes(ctx -> {
                            ServerPlayer p = player(ctx.getSource());
                            if (p == null) return 0;
                            MusicServer.showFavorites(p, 20);
                            return 1;
                        })
                        .then(Commands.argument("limit", IntegerArgumentType.integer(1, 100))
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    MusicServer.showFavorites(p, IntegerArgumentType.getInteger(ctx, "limit"));
                                    return 1;
                                })))
                .then(Commands.literal("lists")
                        .executes(ctx -> {
                            ServerPlayer p = player(ctx.getSource());
                            if (p == null) return 0;
                            MusicServer.showPlaylists(p);
                            return 1;
                        })
                        .then(Commands.argument("tid", LongArgumentType.longArg())
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    MusicServer.showPlaylist(p, LongArgumentType.getLong(ctx, "tid"), 30);
                                    return 1;
                                })))
                .then(Commands.literal("like")
                        .executes(ctx -> {
                            ServerPlayer p = player(ctx.getSource());
                            if (p == null) return 0;
                            MusicServer.toggleFavorite(p);
                            return 1;
                        }))
                .then(Commands.literal("albums")
                        .then(Commands.argument("keyword", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    MusicServer.showAlbums(p, StringArgumentType.getString(ctx, "keyword"));
                                    return 1;
                                })))
                .then(Commands.literal("album")
                        .executes(ctx -> {
                            ServerPlayer p = player(ctx.getSource());
                            if (p == null) return 0;
                            MusicServer.showAlbum(p, "", 50);
                            return 1;
                        })
                        .then(Commands.argument("mid", StringArgumentType.word())
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    MusicServer.showAlbum(p, StringArgumentType.getString(ctx, "mid"), 50);
                                    return 1;
                                })))
                .then(Commands.literal("add")
                        .then(Commands.argument("target", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    MusicServer.addByKeyword(p, StringArgumentType.getString(ctx, "target"));
                                    return 1;
                                })))
                .then(Commands.literal("play")
                        .then(Commands.argument("target", StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer p = player(ctx.getSource());
                                    if (p == null) return 0;
                                    play(p, StringArgumentType.getString(ctx, "target"));
                                    return 1;
                                })))
                .then(Commands.literal("next")
                        .executes(ctx -> {
                            MusicServer.next(player(ctx.getSource()));
                            return 1;
                        }))
                .then(Commands.literal("stop")
                        .executes(ctx -> {
                            MusicServer.stop(player(ctx.getSource()));
                            return 1;
                        }))
                .then(Commands.literal("pause")
                        .executes(ctx -> {
                            MusicServer.pause(player(ctx.getSource()));
                            return 1;
                        }))
                .then(Commands.literal("resume")
                        .executes(ctx -> {
                            MusicServer.resume(player(ctx.getSource()));
                            return 1;
                        }))
                .then(Commands.literal("volume")
                        .then(Commands.argument("percent", IntegerArgumentType.integer(0, 100))
                                .executes(ctx -> {
                                    int v = IntegerArgumentType.getInteger(ctx, "percent");
                                    MusicServer.setVolume(v);
                                    say(ctx.getSource(), "全服音量：" + v + "%", ChatFormatting.GRAY);
                                    return 1;
                                })))
                .then(Commands.literal("quality")
                        .then(Commands.argument("value", StringArgumentType.word())
                                .executes(ctx -> {
                                    String v = StringArgumentType.getString(ctx, "value");
                                    if (!v.equals("128") && !v.equals("320")) {
                                        say(ctx.getSource(), "音质只能是 128 或 320", ChatFormatting.RED);
                                        return 0;
                                    }
                                    com.qqmusicbox.ServerConfig.get().quality = v;
                                    com.qqmusicbox.ServerConfig.get().save();
                                    say(ctx.getSource(), "下载音质已设为 " + v + "k（对下一首生效）", ChatFormatting.GRAY);
                                    return 1;
                                })))
                .then(Commands.literal("list")
                        .executes(ctx -> {
                            list(ctx.getSource());
                            if (ctx.getSource().getEntity() instanceof ServerPlayer sp) {
                                MusicServer.showQueue(sp);
                            }
                            return 1;
                        }))
                .then(Commands.literal("status")
                        .executes(ctx -> {
                            status(ctx.getSource());
                            return 1;
                        })));
    }

    private static void play(ServerPlayer player, String target) {
        String t = target.trim();
        if (t.matches("\\d{1,3}")) {
            int idx = Integer.parseInt(t);
            List<QqApi.Song> last = MusicServer.lastSearch(player);
            if (idx >= 1 && idx <= last.size()) {
                MusicServer.enqueue(player, last.get(idx - 1));
                return;
            }
            say(player.createCommandSourceStack(), "搜索结果里没有第 " + idx + " 首，先 /qqmusic search <关键词>", ChatFormatting.RED);
            return;
        }
        MusicServer.playByKeyword(player, t);
    }

    private static int loginWx(CommandSourceStack source) {
        ServerPlayer p = player(source);
        if (p == null) return 0;
        if (MusicServer.loggedIn()) {
            say(source, "当前已登录 uin=" + currentUin() + "（换号先 /qqmusic logout）", ChatFormatting.YELLOW);
            return 1;
        }
        MusicServer.beginWxLogin(p);
        return 1;
    }

    private static int loginApp(CommandSourceStack source) {
        ServerPlayer p = player(source);
        if (p == null) return 0;
        if (MusicServer.loggedIn()) {
            say(source, "当前已登录 uin=" + currentUin() + "（换号先 /qqmusic logout）", ChatFormatting.YELLOW);
            return 1;
        }
        MusicServer.beginAppLogin(p);
        return 1;
    }

    private static int loginQq(CommandSourceStack source) {
        ServerPlayer p = player(source);
        if (p == null) return 0;
        if (MusicServer.loggedIn()) {
            say(source, "当前已登录 uin=" + currentUin() + "（换号先 /qqmusic logout）", ChatFormatting.YELLOW);
            return 1;
        }
        MusicServer.beginQrLogin(p);
        return 1;
    }

    private static String currentUin() {
        String uin = QqApi.digitsOnly(MusicServer.cookies().getOrDefault("uin", "0"));
        return "0".equals(uin) ? "?" : uin;
    }

    private static int login(CommandSourceStack source) {
        ServerPlayer p = player(source);
        if (p == null) return 0;
        if (MusicServer.loggedIn()) {
            say(source, "当前已登录：uin=" + currentUin() + "（如需换号先 /qqmusic logout）", ChatFormatting.YELLOW);
            return 1;
        }
        MusicServer.beginQrLogin(p);
        return 1;
    }

    private static void list(CommandSourceStack source) {
        List<QqApi.Song> queue = MusicServer.queueSnapshot();
        MusicServer.Current c = MusicServer.current();
        if (c == null) {
            say(source, "当前没有播放，队列：" + queue.size() + " 首", ChatFormatting.GRAY);
        } else {
            say(source, "正在播放：" + c.song.title + " - " + c.song.artist
                    + " [" + MusicServer.time((int) (c.elapsedMs() / 1000)) + "/"
                    + MusicServer.time(c.song.durationSec) + "]", ChatFormatting.AQUA);
        }
        for (int i = 0; i < queue.size(); i++) {
            QqApi.Song s = queue.get(i);
            say(source, " " + (i + 1) + ". " + s.title + " - " + s.artist, ChatFormatting.GRAY);
        }
    }

    private static void status(CommandSourceStack source) {
        say(source, "账号：" + (MusicServer.loggedIn()
                ? (MusicServer.nickname().isEmpty() ? "已登录" : MusicServer.nickname())
                : "未登录（/qqmusic login）"), ChatFormatting.AQUA);
        say(source, "全服音量：" + MusicServer.volume() + "%  音质：" + ServerConfig.get().quality
                + "  队列：" + MusicServer.queueSnapshot().size() + " 首", ChatFormatting.GRAY);
        MusicServer.Current c = MusicServer.current();
        if (c != null) {
            say(source, "正在播放：" + c.song.title + " - " + c.song.artist
                    + (c.paused ? "（已暂停）" : ""), ChatFormatting.GREEN);
        }
    }

    private static void help(CommandSourceStack source) {
        say(source, "QQ音乐盒命令：", ChatFormatting.AQUA);
        line(source, "/qqmusic login", "手机 QQ 音乐 App 扫码登录（微信登录的号也能扫）");
        line(source, "/qqmusic login qq", "手机 QQ 扫码登录（QQ 号）");
        line(source, "/qqmusic login cookie <uin=..; qm_keyst=..>", "用浏览器 Cookie 登录");
        line(source, "/qqmusic search <关键词>", "搜歌，点结果直接播放");
        line(source, "/qqmusic fav [数量]", "列出「我喜欢」里的歌（点歌名播放）");
        line(source, "/qqmusic like", "把当前播放的歌收藏/取消收藏到「我喜欢」");
        line(source, "/qqmusic albums <关键词>", "搜专辑，点专辑名列出曲目");
        line(source, "/qqmusic album [mid]", "列出专辑曲目（不填 = 当前歌曲所在专辑）");
        line(source, "/qqmusic lists [tid]", "我的歌单列表 / 列出某个歌单的歌");
        line(source, "/qqmusic play <序号|关键词>", "播放搜索结果某一首，或直接搜关键词播放");
        line(source, "/qqmusic next | stop | pause | resume", "切歌 / 停止 / 暂停 / 继续");
        line(source, "/qqmusic volume <0-100>", "全服音量");
        line(source, "/qqmusic list | status | logout", "队列 / 状态 / 退出登录");
        line(source, "F8", "打开音乐盒界面（音量、点歌）");
    }

    private static void line(CommandSourceStack source, String cmd, String desc) {
        Component c = Component.literal("  " + cmd).withStyle(Style.EMPTY
                .withColor(ChatFormatting.WHITE)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, cmd.startsWith("/") ? cmd : ""))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("点我填入命令"))))
                .append(Component.literal("  " + desc).withStyle(ChatFormatting.DARK_GRAY));
        source.sendSystemMessage(c);
    }

    private static ServerPlayer player(CommandSourceStack source) {
        try {
            return source.getPlayerOrException();
        } catch (Exception e) {
            say(source, "这条命令需要在游戏里执行", ChatFormatting.RED);
            return null;
        }
    }

    private static void say(CommandSourceStack source, String text, ChatFormatting color) {
        source.sendSystemMessage(Component.literal("[QQ音乐] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(text).withStyle(color)));
    }
}
