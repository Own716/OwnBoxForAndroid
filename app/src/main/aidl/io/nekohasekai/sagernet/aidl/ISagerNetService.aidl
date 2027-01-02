package io.nekohasekai.sagernet.aidl;

import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback;
import io.nekohasekai.sagernet.aidl.LiveStatsBatch;
import io.nekohasekai.sagernet.aidl.SpeedDisplayData;

interface ISagerNetService {
  int getState();
  String getProfileName();

  void registerCallback(in ISagerNetServiceCallback cb, int id);
  oneway void unregisterCallback(in ISagerNetServiceCallback cb);
  oneway void resetTraffic(in long[] profileIds);

  int urlTest();
  int urlTestCustomUrl(String url, int timeoutMs);
  oneway void postNotificationSpeed(in SpeedDisplayData speed);

  String getActiveStrategySnapshotJson();
  String checkActiveStrategyNowJson();
  String pinActiveStrategyMember(long memberProfileId);

  String getActiveConnectionsJson();
  boolean closeActiveConnection(String id);
  void closeAllActiveConnections();
  void clearClosedConnections();

  LiveStatsBatch liveStats(long session, long afterSerial);
  long getServicePssBytes();
  void flushTrafficStats();
  String getSessionTrafficStatsJson();
  String getPendingTrafficStatsJson();
  void clearSessionTrafficStats();
  void deleteProfileTrafficStats(long profileId);

  String queryActiveDnsJson(String paramsJson);
  String runActiveNatTestJson(String paramsJson);
  oneway void cancelActiveNatTest();

  boolean startActiveToolboxSpeedTest(String paramsJson);
  String getActiveToolboxSpeedTestJson();
  oneway void cancelActiveToolboxSpeedTest();
  String probeActiveToolboxSpeedTestJson(String paramsJson);
  String listActiveToolboxSpeedTestServersJson(String paramsJson);
  String getPendingToolboxTrafficJson();

  String traceActiveRouteJson(String paramsJson);
  String traceActiveDnsJson(String paramsJson);
  String listLocalRuleSetsJson();
  String lookupRuleSetsJson(String paramsJson);

  String getNodeTopologyConnectionsJson(long profileId, in long[] strategyIds);
  String probeNodeTopologyExitIp(long profileId);
  oneway void cancelToolboxRequest(String id);
  String probeNodeTopologyJson(long profileId, String id);
  oneway void updateToolboxSpeedNotification(String requestId, boolean direct, long txRate, long rxRate);
  oneway void clearToolboxSpeedNotification(String requestId);
  int urlTestActiveAmneziaWG(long profileId, String url, int timeoutMs);
  String refreshRuleSet(String tag, String url);
  String exportRedactedRuntimeConfigFile();
}
