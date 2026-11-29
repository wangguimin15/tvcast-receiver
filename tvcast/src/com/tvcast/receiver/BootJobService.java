package com.tvcast.receiver;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 持久化 Job：开机后由系统自动拉起（不依赖 BOOT_COMPLETED 广播，
 * 某些电视 ROM 会拦截广播），保证重启后投屏仍可发现。
 */
public class BootJobService extends JobService {

    private static final int JOB_ID = 0x5456;

    public static void schedule(Context context) {
        try {
            JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID,
                    new ComponentName(context, BootJobService.class))
                    .setPersisted(true)
                    .setMinimumLatency(1000)
                    .setOverrideDeadline(300000);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                b.setImportantWhileForeground(true);
            }
            js.schedule(b.build());
            AppLog.i("Boot", "持久化启动任务已登记");
        } catch (Throwable t) {
            AppLog.w("Boot", "schedule failed: " + t);
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        Context ctx = getApplicationContext();
        Prefs prefs = new Prefs(ctx);
        if (prefs.bootStart()) {
            AppLog.i("Boot", "Job 触发：拉起接收服务");
            try {
                ctx.startForegroundService(new Intent(ctx, CastService.class)
                        .setAction(CastService.ACTION_START));
            } catch (Throwable t) {
                AppLog.e("Boot", "CastService 启动失败", t);
            }
            boolean wanted = ctx.getSharedPreferences("tvcast", 0)
                    .getBoolean("airplayWanted", true);
            if (wanted) {
                try {
                    java.io.FileOutputStream out = new java.io.FileOutputStream(
                            new java.io.File(ctx.getFilesDir(), "airplay_name"));
                    out.write(prefs.deviceName().getBytes("UTF-8"));
                    out.close();
                    ctx.startForegroundService(new Intent(ctx,
                            com.codelphi.airplay.AirPlayService.class));
                    AppLog.i("Boot", "Job 已拉起 AirPlay");
                } catch (Throwable t) {
                    AppLog.e("Boot", "AirPlay 启动失败", t);
                }
            }
        }
        jobFinished(params, false);
        schedule(ctx);      /* 继续保留，覆盖下一次重启 */
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
