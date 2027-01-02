package io.nekohasekai.sagernet

object Key {

    const val DB_PUBLIC = "configuration.db"
    const val DB_PROFILE = "sager_net.db"

    const val PERSIST_ACROSS_REBOOT = "isAutoConnect"

    const val CLEAR_CACHE = "clearCache"

    const val APP_EXPERT = "isExpert"
    const val APP_THEME = "appTheme"
    const val USE_SYSTEM_THEME = "useSystemTheme"
    const val NIGHT_THEME = "nightTheme"
    const val APP_ICON_MODE = "appIconMode"
    const val APP_LANGUAGE = "appLanguage"
    const val SHOW_GROUP_IN_NOTIFICATION = "showGroupInNotification"
    const val NOTIFICATION_ACTIONS = "notificationActions"
    const val LIVE_UPDATE_ENABLED = "liveUpdateEnabled"
    const val LIVE_UPDATE_SHOW_CAPSULE = "liveUpdateShowCapsule"
    const val LIVE_UPDATE_PRESET = "liveUpdatePreset"
    const val LIVE_UPDATE_COLLAPSED_FORMAT = "liveUpdateCollapsedFormat"
    const val LIVE_UPDATE_TITLE_FORMAT = "liveUpdateTitleFormat"
    const val LIVE_UPDATE_CONTENT_FORMAT = "liveUpdateContentFormat"
    const val LIVE_UPDATE_SUBTEXT_FORMAT = "liveUpdateSubtextFormat"
    const val SERVICE_MODE = "serviceMode"
    const val MODE_VPN = "vpn"
    const val MODE_PROXY = "proxy"

    const val GLOBAL_CUSTOM_CONFIG = "globalCustomConfig"

    const val REMOTE_DNS = "remoteDns"
    const val DIRECT_DNS = "directDns"
    const val ENABLE_DNS_ROUTING = "enableDnsRouting"
    const val ENABLE_FAKEDNS = "enableFakeDns"

    const val IPV6_MODE = "ipv6Mode"

    const val PROXY_APPS = "proxyApps"
    const val BYPASS_MODE = "bypassMode"
    const val INDIVIDUAL = "individual"
    const val METERED_NETWORK = "meteredNetwork"

    const val TRAFFIC_SNIFFING = "trafficSniffing"
    const val RESOLVE_DESTINATION = "resolveDestination"

    const val BYPASS_LAN = "bypassLan"
    const val BYPASS_LAN_IN_CORE = "bypassLanInCore"
    const val CONCURRENT_DIAL = "concurrentDial" // 留作未来补回并发拨号功能
    const val DUAL_NETWORK_ACCELERATION = "dualNetworkAcceleration"
    const val AUTO_SELECT_LOWEST_LATENCY = "autoSelectLowestLatency"

    const val MIXED_PORT = "mixedPort"
    const val DISABLE_MIXED_INBOUND = "disableMixedInbound"
    const val MIXED_USERNAME = "mixedUsername" // 混合入站认证用户名；留空即不启用认证
    const val MIXED_PASSWORD = "mixedPassword" // 混合入站认证密码
    const val MIXED_AUTH_CONFIG = "mixedAuthConfig" // 设置页「配置身份验证」入口，仅 UI 查找用
    const val ALLOW_ACCESS = "allowAccess"
    const val SPEED_INTERVAL = "speedInterval"
    const val SHOW_DIRECT_SPEED = "showDirectSpeed"
    const val COLLAPSE_TILE_PANEL = "collapseTilePanel"
    const val SHOW_LANDING_IP = "showLandingIp" // Boolean in older installations and backups
    const val LANDING_IP_MODE = "landingIpMode"
    const val HIDE_LANDING_IP_ADDRESS = "hide_landing_ip_address"

    const val HTTP_PROXY_BYPASS = "httpProxyBypass"
    const val DNS_HOSTS = "dnsHosts"
    const val STRICT_ROUTE = "strictRoute"

    const val CONNECTION_TEST_URL = "connectionTestURL"
    const val CONNECTION_TEST_CONCURRENT = "connectionTestConcurrent"
    const val CONNECTION_TEST_TIMEOUT = "connectionTestTimeout"

    const val SPEED_TEST_MODE = "speedTestMode"
    const val SPEED_TEST_TIMEOUT_MS = "speedTestTimeoutMs"
    const val SPEED_TEST_SERVER_LIST_URL = "speedTestServerListURL"
    const val SPEED_TEST_FALLBACK_SERVER_LIST_URL = "speedTestFallbackServerListURL"
    const val SIMPLE_DOWNLOAD_URL = "simpleDownloadURL"

    const val NETWORK_CHANGE_RESET_CONNECTIONS = "networkChangeResetConnections"
    const val WAKE_RESET_CONNECTIONS = "wakeResetConnections"
    const val RULES_PROVIDER = "rulesProvider"
    const val LOG_LEVEL = "logLevel"
    const val LOG_BUF_SIZE = "logBufSize"
    const val MTU = "mtu"
    const val ALWAYS_SHOW_ADDRESS = "alwaysShowAddress"
    const val COMPACT_PROFILE_ROWS = "compactProfileRows"
    const val COMPACT_GROUP_CARDS = "compactGroupCards"

    const val RULES_GEOSITE_URL = "rulesGeositeUrl"
    const val RULES_GEOIP_URL = "rulesGeoipUrl"
    const val RULES_UPDATE_INTERVAL = "rulesUpdateInterval"

    // Protocol Settings
    const val GLOBAL_ALLOW_INSECURE = "globalAllowInsecure"

    const val ACQUIRE_WAKE_LOCK = "acquireWakeLock"
    const val HIDE_FROM_RECENT_APPS = "hideFromRecentApps"
    const val PREVIEW_HINT_DISMISSED_VERSION = "previewHintDismissedVersion"
    const val SHOW_BOTTOM_BAR = "showBottomBar"
    const val BOTTOM_BAR_STYLE = "bottomBarStyle"
    const val MOTION_EFFECT_LEVEL = "motionEffectLevel"
    const val CONFIRM_PROFILE_DELETE = "confirmProfileDelete"
    const val GROUP_LAYOUT_MODE = "groupLayoutMode"
    const val PROFILE_CARD_STYLE = "profileCardStyle"
    const val PROFILE_VIEW_MODE = "profileViewMode"
    const val SHOW_BALANCER_SUMMARY = "showBalancerSummary"
    const val SHOW_CHAIN_SUMMARY = "showChainSummary"
    const val SHOW_PROFILE_TRAFFIC = "showProfileTraffic"
    const val SHOW_SUBSCRIPTION_INFO_CARD = "show_subscription_info_card"
    const val HAPTIC_FEEDBACK = "hapticFeedback"
    const val SHOW_ALL_GROUPS_TAB = "showAllGroupsTab"
    const val ALL_GROUPS_ORDER = "allGroupsOrder"

    const val UI_IGNORE_SYSTEM_FONT_SCALE = "uiIgnoreSystemFontScale"
    const val UI_GLOBAL_SCALE = "uiGlobalScale"
    const val UI_FONT_SCALE = "uiFontScale"
    const val UI_TOOLBAR_TITLE_SCALE = "uiToolbarTitleScale"
    const val UI_TOOLBAR_ICON_SCALE = "uiToolbarIconScale"
    const val UI_TAB_BAR_SCALE = "uiTabBarScale"
    const val UI_DRAWER_SCALE = "uiDrawerScale"
    const val UI_PROFILE_CARD_SCALE = "uiProfileCardScale"
    const val UI_BOTTOM_BAR_SCALE = "uiBottomBarScale"

    const val ALLOW_INSECURE_ON_REQUEST = "allowInsecureOnRequest"

    // Memory & performance mode: false = extreme low memory (default); true = high perf / high RAM
    const val PERFORMANCE_PRIORITY_MODE = "performancePriorityMode"

    const val TUN_IMPLEMENTATION = "tunImplementation"
    const val PROFILE_TRAFFIC_STATISTICS = "profileTrafficStatistics"
    const val TRAFFIC_HISTORY = "trafficHistoryEnabled"
    const val ACTIVE_CONNECTION_STATS = "activeConnectionStatsEnabled"

    const val PROFILE_DIRTY = "profileDirty"
    const val PROFILE_ID = "profileId"
    const val PROFILE_NAME = "profileName"
    const val PROFILE_GROUP = "profileGroup"
    const val PROFILE_CURRENT = "profileCurrent"

    const val SERVER_ADDRESS = "serverAddress"
    const val SERVER_PORT = "serverPort"
    const val SERVER_USERNAME = "serverUsername"
    const val SERVER_PASSWORD = "serverPassword"
    const val SERVER_METHOD = "serverMethod"
    const val SERVER_PASSWORD1 = "serverPassword1"

    const val PROTOCOL_VERSION = "protocolVersion"

    const val SERVER_PROTOCOL = "serverProtocol"
    const val SERVER_OBFS = "serverObfs"
    const val SERVER_OBFS_TYPE = "serverObfsType"

    const val SERVER_PROTOCOL_PARAM = "serverProtocolParam"
    const val SERVER_OBFS_PARAM = "serverObfsParam"

    const val SERVER_NETWORK = "serverNetwork"
    const val SERVER_HOST = "serverHost"
    const val SERVER_PATH = "serverPath"
    const val SERVER_SNI = "serverSNI"
    const val SERVER_ENCRYPTION = "serverEncryption"
    const val SERVER_ALPN = "serverALPN"
    const val SERVER_CERTIFICATES = "serverCertificates"
    const val SERVER_PIN_SHA256 = "serverPinSha256"
    const val SERVER_MTU = "serverMTU"

    const val SERVER_CONFIG = "serverConfig"
    const val SERVER_CUSTOM = "serverCustom"
    const val SERVER_CUSTOM_OUTBOUND = "serverCustomOutbound"

    const val SERVER_SECURITY_CATEGORY = "serverSecurityCategory"
    const val SERVER_TLS_CAMOUFLAGE_CATEGORY = "serverTlsCamouflageCategory"
    const val SERVER_ECH_CATEORY = "serverECHCategory"
    const val SERVER_WS_CATEGORY = "serverWsCategory"
    const val SERVER_SS_CATEGORY = "serverSsCategory"
    const val SERVER_HEADERS = "serverHeaders"
    const val SERVER_ALLOW_INSECURE = "serverAllowInsecure"

    const val SERVER_AUTH_TYPE = "serverAuthType"
    const val SERVER_UPLOAD_SPEED = "serverUploadSpeed"
    const val SERVER_DOWNLOAD_SPEED = "serverDownloadSpeed"
    const val SERVER_STREAM_RECEIVE_WINDOW = "serverStreamReceiveWindow"
    const val SERVER_CONNECTION_RECEIVE_WINDOW = "serverConnectionReceiveWindow"
    const val SERVER_DISABLE_MTU_DISCOVERY = "serverDisableMtuDiscovery"
    const val SERVER_HOP_INTERVAL = "hopInterval"

    const val SERVER_PRIVATE_KEY = "serverPrivateKey"
    const val SERVER_INSECURE_CONCURRENCY = "serverInsecureConcurrency"

    const val SERVER_UDP_RELAY_MODE = "serverUDPRelayMode"
    const val SERVER_CONGESTION_CONTROLLER = "serverCongestionController"
    const val SERVER_DISABLE_SNI = "serverDisableSNI"
    const val SERVER_REDUCE_RTT = "serverReduceRTT"

    const val SERVER_USER_ID = "serverUserId"
    const val SERVER_PINNED_CERT_CHAIN_SHA256 = "serverPinnedCertChainSha256"

    const val ROUTE_NAME = "routeName"
    const val ROUTE_DOMAIN = "routeDomain"
    const val ROUTE_IP = "routeIP"
    const val ROUTE_PORT = "routePort"
    const val ROUTE_SOURCE_PORT = "routeSourcePort"
    const val ROUTE_NETWORK = "routeNetwork"
    const val ROUTE_SOURCE = "routeSource"
    const val ROUTE_PROTOCOL = "routeProtocol"
    const val ROUTE_RULESET = "routeRuleset"
    const val ROUTE_OUTBOUND = "routeOutbound"
    const val ROUTE_PACKAGES = "routePackages"

    const val GROUP_NAME = "groupName"
    const val GROUP_TYPE = "groupType"
    const val GROUP_ORDER = "groupOrder"
    const val GROUP_IS_SELECTOR = "groupIsSelector"
    const val GROUP_FRONT_PROXY = "groupFrontProxy"
    const val GROUP_LANDING_PROXY = "groupLandingProxy"

    const val GROUP_SUBSCRIPTION = "groupSubscription"
    const val SUBSCRIPTION_LINK = "subscriptionLink"
    const val SUBSCRIPTION_FORCE_RESOLVE = "subscriptionForceResolve"
    const val SUBSCRIPTION_DEDUPLICATION = "subscriptionDeduplication"
    const val SUBSCRIPTION_UPDATE = "subscriptionUpdate"
    const val SUBSCRIPTION_UPDATE_MODE_OVERRIDE = "subscriptionUpdateModeOverride"
    const val SUBSCRIPTION_USER_AGENT = "subscriptionUserAgent"
    const val SUBSCRIPTION_LOCK_USER_AGENT = "subscriptionLockUserAgent"
    const val SUBSCRIPTION_RETAIN_VALID_NODES = "subscriptionRetainValidNodes"
    const val DEFAULT_SUBSCRIPTION_USER_AGENT = "defaultSubscriptionUserAgent"
    const val SUBSCRIPTION_SEND_HWID_HEADERS = "subscriptionSendHwidHeaders"
    const val SUBSCRIPTION_UPDATE_CONNECTION_MODE = "subscriptionUpdateConnectionMode"
    const val UPDATE_SUBSCRIPTIONS_ON_LAUNCH = "updateSubscriptionsOnLaunch"
    const val SUBSCRIPTION_AUTO_UPDATE = "subscriptionAutoUpdate"
    const val SUBSCRIPTION_AUTO_UPDATE_DELAY = "subscriptionAutoUpdateDelay"
    const val SUBSCRIPTION_FILTER_MODE = "subscriptionFilterMode"
    const val SUBSCRIPTION_FILTER_REGEX = "subscriptionFilterRegex"
    const val SUBSCRIPTION_SERVER_DNS = "subscriptionServerDns"
    const val HIDE_UNAVAILABLE_PROFILES = "hideUnavailableProfiles"

    //

    const val APP_TLS_VERSION = "appTLSVersion"
    const val ENABLE_CLASH_API = "enableClashAPI"
    const val ENABLE_CONNECTIONS_MONITOR = "enableConnectionsMonitor"

    const val ENABLE_TLS_FRAGMENT = "enableTLSFragment"

    const val FRAGMENT_LENGTH = "fragmentLength"
    const val FRAGMENT_INTERVAL = "fragmentInterval"

    const val WEBDAV_SERVER = "webdavServer"
    const val WEBDAV_USERNAME = "webdavUsername"
    const val WEBDAV_PASSWORD = "webdavPassword"
    const val WEBDAV_PATH = "webdavPath"

    const val GLOBAL_MODE = "globalMode"
    const val SMART_MODE = "smartMode"
    const val SMART_ROUTE_COUNTRY = "smartRouteCountry"
    const val BLOCK_QUIC = "blockQuic"
    const val SMART_AUTO_STOP = "smartAutoStop"
    const val SMART_AUTO_STOP_NETWORKS = "smartAutoStopNetworks"
}

object TunImplementation {
    const val GVISOR = 0
    const val SYSTEM = 1
    const val MIXED = 2
    const val SING_TUN = 3
}

object IPv6Mode {
    const val DISABLE = 0
    const val ENABLE = 1
    const val PREFER = 2
    const val ONLY = 3
}

object GroupType {
    const val BASIC = 0
    const val SUBSCRIPTION = 1
}

object GroupOrder {
    const val ORIGIN = 0
    const val BY_NAME = 1
    const val BY_DELAY = 2
}

object SubscriptionFilterMode {
    const val DISABLED = 0
    const val INCLUDE = 1
    const val EXCLUDE = 2
}

object Action {
    const val SERVICE = "io.nekohasekai.sagernet.SERVICE"
    const val CLOSE = "io.nekohasekai.sagernet.CLOSE"
    const val RELOAD = "io.nekohasekai.sagernet.RELOAD"
    const val PROFILES_DELETED = "com.ownbox.app.PROFILES_DELETED"
    const val RESTART = "io.nekohasekai.sagernet.RESTART"

    // const val SWITCH_WAKE_LOCK = "io.nekohasekai.sagernet.SWITCH_WAKELOCK"
    const val RESET_UPSTREAM_CONNECTIONS = "com.ownbox.app.RESET_UPSTREAM_CONNECTIONS"
    const val SWITCH_PERFORMANCE_MODE = "com.ownbox.app.SWITCH_PERFORMANCE_MODE"
    const val SWITCH_TRAFFIC_HISTORY = "com.ownbox.app.SWITCH_TRAFFIC_HISTORY"
    const val EXTRA_ENABLED = "enabled"
    const val SWITCH_NEXT = "io.nekohasekai.sagernet.SWITCH_NEXT"
    const val SWITCH_PREVIOUS = "io.nekohasekai.sagernet.SWITCH_PREVIOUS"
    const val SWITCH_PROFILE = "io.nekohasekai.sagernet.SWITCH_PROFILE"
    const val REFRESH_NOTIFICATION = "io.nekohasekai.sagernet.REFRESH_NOTIFICATION"
    const val REFRESH_SMART_AUTO_STOP = "com.ownbox.app.REFRESH_SMART_AUTO_STOP"
    const val SMART_RESUME = "com.ownbox.app.SMART_RESUME"
    const val EXTRA_PROFILE_ID = "profile_id"
}
