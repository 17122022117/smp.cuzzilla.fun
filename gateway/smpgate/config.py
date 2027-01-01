"""Configuration from environment variables."""
from __future__ import annotations

import os
from dataclasses import dataclass
from urllib.parse import urlsplit


class ConfigError(Exception):
    pass


def _req(name: str) -> str:
    v = os.environ.get(name, "").strip()
    if not v:
        raise ConfigError(f"{name} is required")
    return v


@dataclass
class Config:
    public_url: str            # https://play.smp.cuzzilla.fun:8443  (no trailing slash)
    discord_client_id: str
    discord_client_secret: str
    discord_bot_token: str
    guild_id: str
    required_role_id: str | None
    session_secret: str
    velocity_host: str = "velocity"
    velocity_port: int = 25565
    proxy_protocol: bool = True
    forward_host: str = ""      # address put in the rewritten handshake; defaults to public hostname
    museum_host: str = "season0.museum"   # handshake address for /connect/season0: Velocity forced host -> museum
    kitpvp_host: str = "kitpvp.arena"     # handshake address for /connect/kitpvp: Velocity forced host -> kitpvp
    fps_host: str = "fps.arena"           # handshake address for /connect/fps: Velocity forced host -> fps (guns)
    race_host: str = "race.track"         # handshake address for /connect/race: Velocity forced host -> race (racing)
    plots_host: str = "plots.build"       # handshake address for /connect/plots: Velocity forced host -> plots
    plots_live: bool = False   # PLOTS_LIVE=1: the plots are open (plots/README.md); until then /plots/ and /connect/plots are shut
    plots_server: str = "plots"           # where the plot server answers pings (plots.py: is it awake?)
    plots_port: int = 25565
    plots_wake: str = ""                  # PLOTS_WAKE: the file whose time wakes it; empty = nothing to wake
    plots_state: str = ""                 # PLOTS_STATE: run.sh's one word about what it is doing (read only)
    brawl_host: str = "brawl.arena"       # the same for Brawl (docs/BRAWL-PLAN.md): /connect/brawl
    brawl_live: bool = False              # BRAWL_LIVE=1: open to players (brawl/README.md)
    brawl_server: str = "brawl"           # sleeps like the plots (plots.py)
    brawl_port: int = 25565
    brawl_wake: str = ""                  # BRAWL_WAKE
    brawl_state: str = ""                 # BRAWL_STATE
    brawl_secret: str = ""                # its smp-polish (BRAWL_EVENT_SECRET): voice positions for its own players
    voice_secret: str = ""     # the smp's smp-polish -> /internal/* (BOT_EVENT_SECRET); empty = voice positions off
    museum_secret: str = ""    # Season 0's smp-polish (MUSEUM_EVENT_SECRET): its own players' positions + its stats only
    kitpvp_secret: str = ""    # the arena's smp-polish (KITPVP_EVENT_SECRET): same, for kitpvp
    fps_secret: str = ""       # the deathmatch server's smp-polish (FPS_EVENT_SECRET): same, for fps
    race_secret: str = ""      # the racing server's smp-polish (RACE_EVENT_SECRET): same, for race
    plots_secret: str = ""     # the plot server's smp-polish (PLOTS_EVENT_SECRET): only it may save builds (builds.py)
    race_server: str = "race"             # where the racing server answers pings, on this computer or a second one (plots.py)
    race_port: int = 25565
    race_wake: str = ""                   # always empty: it never sleeps, it can only be away
    race_live: bool = False    # RACE_LIVE=1: racing is open (race/README.md); until then /race/, /connect/race and the stats tab are shut
    backup_dir: str = ""       # gateway self-backup (backup.py); empty = off
    opens_at: float = 0.0      # SMP_OPENS_AT (tools/launch.py): while set, the SMP is shut (Season 0 stays open)
    bot_url: str = "http://bot:8090"   # BOT_URL: the bot's internal /event (gallery posts in its channel)
    owner_id: str = ""         # DISCORD_OWNER_ID: always allowed in (the owner checks the world before it opens)
    loadtest_until: float = 0.0  # LOADTEST_UNTIL: until when "loadtest-*" bot accounts count as members (load tests)
    backup_hours: float = 6.0
    backup_keep: int = 20
    db_path: str = "/data/gateway.db"
    bind_host: str = "0.0.0.0"
    bind_port: int = 8080
    game_path: str = "/game/"
    session_days: int = 30
    member_cache_seconds: int = 300
    recheck_seconds: int = 300
    guild_name: str = ""        # shown on the login/error pages ("the X Discord server"); not secret, kept out of git
    member_grace_seconds: int = 86400  # keep trusting a known member this long if Discord is down
    discord_api_base: str = "https://discord.com/api/v10"  # overridable for local tests only

    @property
    def origin(self) -> str:
        u = urlsplit(self.public_url)
        return f"{u.scheme}://{u.netloc}"

    @property
    def hostname(self) -> str:
        return urlsplit(self.public_url).hostname or ""

    @property
    def ws_url(self) -> str:
        u = urlsplit(self.public_url)
        scheme = "wss" if u.scheme == "https" else "ws"
        return f"{scheme}://{u.netloc}/connect"

    @property
    def redirect_uri(self) -> str:
        return self.public_url + "/callback"

    @property
    def secure_cookies(self) -> bool:
        return self.public_url.startswith("https://")

    @classmethod
    def from_env(cls) -> "Config":
        public_url = _req("PUBLIC_URL").rstrip("/")
        if not public_url.startswith(("https://", "http://")):
            raise ConfigError("PUBLIC_URL must start with https://")
        secret = _req("SESSION_SECRET")
        if len(secret) < 32:
            raise ConfigError("SESSION_SECRET must be at least 32 characters")
        env = os.environ.get
        cfg = cls(
            public_url=public_url,
            discord_client_id=_req("DISCORD_CLIENT_ID"),
            discord_client_secret=_req("DISCORD_CLIENT_SECRET"),
            discord_bot_token=_req("DISCORD_BOT_TOKEN"),
            guild_id=_req("GUILD_ID"),
            required_role_id=(env("REQUIRED_ROLE_ID") or "").strip() or None,
            session_secret=secret,
            velocity_host=env("VELOCITY_HOST", "velocity"),
            velocity_port=int(env("VELOCITY_PORT", "25565")),
            proxy_protocol=env("PROXY_PROTOCOL", "true").lower() in ("1", "true", "yes"),
            forward_host=env("FORWARD_HOST", ""),
            museum_host=env("MUSEUM_HOST", "season0.museum"),
            kitpvp_host=env("KITPVP_HOST", "kitpvp.arena"),
            fps_host=env("FPS_HOST", "fps.arena"),
            race_host=env("RACE_HOST", "race.track"),
            voice_secret=env("BOT_EVENT_SECRET", ""),
            museum_secret=env("MUSEUM_EVENT_SECRET", ""),
            kitpvp_secret=env("KITPVP_EVENT_SECRET", ""),
            fps_secret=env("FPS_EVENT_SECRET", ""),
            race_secret=env("RACE_EVENT_SECRET", ""),
            plots_secret=env("PLOTS_EVENT_SECRET", ""),
            plots_host=env("PLOTS_HOST", "plots.build"),
            plots_live=env("PLOTS_LIVE", "0").strip().lower() in ("1", "true", "yes"),
            plots_server=env("PLOTS_SERVER", "plots"),
            plots_port=int(env("PLOTS_PORT", "25565")),
            plots_wake=env("PLOTS_WAKE", ""),
            plots_state=env("PLOTS_STATE", ""),
            brawl_secret=env("BRAWL_EVENT_SECRET", ""),
            brawl_host=env("BRAWL_HOST", "brawl.arena"),
            brawl_live=env("BRAWL_LIVE", "0").strip().lower() in ("1", "true", "yes"),
            brawl_server=env("BRAWL_SERVER", "brawl"),
            brawl_port=int(env("BRAWL_PORT", "25565")),
            brawl_wake=env("BRAWL_WAKE", ""),
            brawl_state=env("BRAWL_STATE", ""),
            race_server=env("RACE_SERVER", "race"),
            race_port=int(env("RACE_PORT", "25565")),
            race_live=env("RACE_LIVE", "0").strip().lower() in ("1", "true", "yes"),
            backup_dir=env("BACKUP_DIR", ""),
            opens_at=float(env("SMP_OPENS_AT", "") or 0),
            owner_id=env("DISCORD_OWNER_ID", "").strip(),
            bot_url=env("BOT_URL", "http://bot:8090"),
            loadtest_until=float(env("LOADTEST_UNTIL", "") or 0),
            backup_hours=float(env("BACKUP_HOURS", "6")),
            backup_keep=int(env("BACKUP_KEEP", "20")),
            db_path=env("DB_PATH", "/data/gateway.db"),
            bind_host=env("BIND_HOST", "0.0.0.0"),
            bind_port=int(env("BIND_PORT", "8080")),
            game_path=env("GAME_PATH", "/game/"),
            session_days=int(env("SESSION_DAYS", "30")),
            member_cache_seconds=int(env("MEMBER_CACHE_SECONDS", "300")),
            recheck_seconds=int(env("RECHECK_SECONDS", "300")),
            discord_api_base=env("DISCORD_API_BASE", "https://discord.com/api/v10").rstrip("/"),
            guild_name=env("GUILD_NAME", "").strip(),
        )
        if not cfg.forward_host:
            cfg.forward_host = cfg.hostname
        return cfg


def internal_source(cfg, header: str) -> str | None:
    """Which server sent an /internal/* request ("smp", "museum", "kitpvp", "fps", "race", "plots", "brawl"), by its secret;
    None = refuse. Each server has its own secret, so a compromised side server can only speak for itself (audit 2026-12-06)."""
    import hmac
    got = (header or "").encode()
    for name, sec in (("smp", cfg.voice_secret), ("museum", getattr(cfg, "museum_secret", "")),
                      ("kitpvp", getattr(cfg, "kitpvp_secret", "")), ("fps", getattr(cfg, "fps_secret", "")),
                      ("race", getattr(cfg, "race_secret", "")), ("plots", getattr(cfg, "plots_secret", "")),
                      ("brawl", getattr(cfg, "brawl_secret", ""))):
        if sec and hmac.compare_digest(got, sec.encode()):
            return name
    return None
