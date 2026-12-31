# WorkManager persists the worker name and host factories may be looked up by name.
-keep class com.kairowan.flowdownload.download.worker.DownloadWorker { public <init>(...); }
-keep,allowoptimization class * implements com.kairowan.flowdownload.FlowDownloadHttpComponentFactory {
    <init>();
    public static ** INSTANCE;
}
-keep,allowoptimization class * implements com.kairowan.flowdownload.FlowDownloadNotificationRenderer {
    <init>();
    public static ** INSTANCE;
}
