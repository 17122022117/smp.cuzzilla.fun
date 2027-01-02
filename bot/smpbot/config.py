"""Bot configuration from environment variables (homelab .env; nothing here is committed)."""
from __future__ import annotations

import os
from dataclasses import dataclass


class ConfigError(Exception):
    pass


def _req(name: str) -> str:
    v = os.environ.get(name, "").strip()
    if not v:
        raise ConfigError(f"{name} is required")
    return v


@dataclass
class Config:
    bot_token: str
    channel_id: int              # the bridged channel (#general); also where transmissions + recaps are posted
    event_secret: str            # shared with smp-polish (SMP_BOT_SECRET)
    rcon_password: str
    rcon_password_museum: str = ""   # RCON_PASSWORD_MUSEUM / _KITPVP: each side server's own (review REG-13); "" = shared
    rcon_password_kitpvp: str = ""
    rcon_password_fps: str = ""
    rcon_password_race: str = ""
    rcon_password_plots: str = ""
    rcon_password_brawl: str = ""
    brawl_live: bool = False         # BRAWL_LIVE=1 (brawl/README.md): the same for Brawl
    plots_live: bool = False         # PLOTS_LIVE=1 (plots/README.md): only then are the plots in cross chat and /online
    race_live: bool = False          # RACE_LIVE=1 (race/README.md): only then is racing in cross chat and /online
    rcon_host: str = "smp"
    rcon_port: int = 25575
    teaser_url: str = "https://smp.cuzzilla.fun"
    gateway_db: str = "/gateway/gateway.db"
    public_url: str = "https://play.smp.cuzzilla.fun:8443"   # PUBLIC_URL (same as the gateway): gallery links
    state_path: str = "/data/bot.json"
    bind_host: str = "0.0.0.0"
    bind_port: int = 8090
    test_phase: bool = False     # SMP_LEVEL=testworld (set by ./ops.sh phase)
    owner_id: int | None = None  # DISCORD_OWNER_ID: gets smp-polish owner notes (lag, anti-nuisance) by DM
    guild_id: int | None = None  # GUILD_ID: slash commands registered there (instant)
    required_role_id: int | None = None   # REQUIRED_ROLE_ID: the gateway's rule, for who may see the channels below
    # the second Discord server (hub.py), all four or none: its bot's secret, and the webhooks of its hidden channels
    hub_secret: str = ""
    hub_chat_hook: str = ""          # game chat, both ways
    hub_news_hook: str = ""          # everything else the bot posts
    hub_gallery_hook: str = ""
    home_chat: bool = True           # DISCORD_HOME_CHAT=0: chat and the small posts only on the second server
    side_secrets: dict | None = None  # KITPVP_/MUSEUM_EVENT_SECRET -> label: their chat reaches Discord (chat + owner notes only)
    side_problems: tuple = ()         # side secrets that are set but too short (ignored): said once at startup (OPS-8)

    @classmethod
    def from_env(cls) -> "Config":
        env = os.environ.get
        secret = _req("BOT_EVENT_SECRET")
        if len(secret) < 32:
            raise ConfigError("BOT_EVENT_SECRET must be at least 32 characters")
        try:
            channel = int(_req("DISCORD_BRIDGE_CHANNEL_ID"))
        except ValueError as e:
            raise ConfigError("DISCORD_BRIDGE_CHANNEL_ID must be a number") from e
        hub = {k: env(k, "").strip() for k in ("HUB_SECRET", "HUB_CHAT_WEBHOOK", "HUB_NEWS_WEBHOOK", "HUB_GALLERY_WEBHOOK")}
        if any(hub.values()):
            if not all(hub.values()):
                raise ConfigError("set all of HUB_* or none; missing: " + ", ".join(k for k, v in hub.items() if not v))
            if len(hub["HUB_SECRET"]) < 32:
                raise ConfigError("HUB_SECRET must be at least 32 characters")
            if not env("GUILD_ID", "").strip().isdigit():
                raise ConfigError("HUB_* needs GUILD_ID")
            for k, v in hub.items():
                if k != "HUB_SECRET" and not v.startswith("https://discord.com/api/webhooks/"):
                    raise ConfigError(f"{k} is not a Discord webhook")
        role = env("REQUIRED_ROLE_ID", "").strip()
        if role and not role.isdigit():
            raise ConfigError("REQUIRED_ROLE_ID must be a number")
        return cls(
            required_role_id=int(role) if role else None,
            hub_secret=hub["HUB_SECRET"],
            hub_chat_hook=hub["HUB_CHAT_WEBHOOK"],
            hub_news_hook=hub["HUB_NEWS_WEBHOOK"],
            hub_gallery_hook=hub["HUB_GALLERY_WEBHOOK"],
            # without a second server the chat has nowhere else to go
            home_chat=not hub["HUB_SECRET"] or env("DISCORD_HOME_CHAT", "1").strip().lower() not in ("0", "false", "no"),
            bot_token=_req("DISCORD_BOT_TOKEN"),
            channel_id=channel,
            event_secret=secret,
            rcon_password=_req("RCON_PASSWORD"),
            rcon_password_museum=env("RCON_PASSWORD_MUSEUM", ""),
            rcon_password_kitpvp=env("RCON_PASSWORD_KITPVP", ""),
            rcon_password_fps=env("RCON_PASSWORD_FPS", ""),
            rcon_password_race=env("RCON_PASSWORD_RACE", ""),
            rcon_password_plots=env("RCON_PASSWORD_PLOTS", ""),
            rcon_password_brawl=env("RCON_PASSWORD_BRAWL", ""),
            brawl_live=env("BRAWL_LIVE", "0").strip().lower() in ("1", "true", "yes"),
            plots_live=env("PLOTS_LIVE", "0").strip().lower() in ("1", "true", "yes"),
            race_live=env("RACE_LIVE", "0").strip().lower() in ("1", "true", "yes"),
            rcon_host=env("RCON_HOST", "smp"),
            rcon_port=int(env("RCON_PORT", "25575")),
            teaser_url=env("TEASER_URL", "https://smp.cuzzilla.fun").rstrip("/"),
            gateway_db=env("GATEWAY_DB", "/gateway/gateway.db"),
            public_url=env("PUBLIC_URL", "https://play.smp.cuzzilla.fun:8443").rstrip("/"),
            state_path=env("BOT_STATE_PATH", "/data/bot.json"),
            bind_port=int(env("BOT_PORT", "8090")),
            test_phase=env("SMP_LEVEL", "world").strip() == "testworld",
            owner_id=int(env("DISCORD_OWNER_ID", "").strip()) if env("DISCORD_OWNER_ID", "").strip().isdigit() else None,
            guild_id=int(env("GUILD_ID", "").strip()) if env("GUILD_ID", "").strip().isdigit() else None,
            side_secrets={v: label for k, label in (("KITPVP_EVENT_SECRET", "kitpvp"), ("FPS_EVENT_SECRET", "deathmatch"), ("RACE_EVENT_SECRET", "racing"), ("PLOTS_EVENT_SECRET", "plots"),
                                                     ("BRAWL_EVENT_SECRET", "brawl"),
                                                     ("MUSEUM_EVENT_SECRET", "season 0"))
                          if len(v := env(k, "").strip()) >= 32},
            side_problems=tuple(k for k in ("KITPVP_EVENT_SECRET", "FPS_EVENT_SECRET", "RACE_EVENT_SECRET", "PLOTS_EVENT_SECRET", "BRAWL_EVENT_SECRET", "MUSEUM_EVENT_SECRET") if 0 < len(env(k, "").strip()) < 32),
        )
