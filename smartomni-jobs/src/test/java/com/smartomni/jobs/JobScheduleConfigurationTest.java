package com.smartomni.jobs;

import org.junit.jupiter.api.Test;
import org.quartz.CronTrigger;
import org.quartz.JobDetail;
import org.quartz.Trigger;

import static org.junit.jupiter.api.Assertions.*;

class JobScheduleConfigurationTest {

    @Test
    void wiresWeeklyRetrainForecastsCronJobInVietnamTimeZone() {
        JobScheduleConfiguration config = new JobScheduleConfiguration();
        String url = "http://ai-service:8087/internal/jobs/retrain-forecasts";

        JobDetail job = config.retrainForecastsJob(url);
        Trigger trigger = config.retrainForecastsTrigger(job, "0 0 2 ? * SUN");

        assertEquals("retrain-forecasts", job.getKey().getName());
        assertEquals(url, job.getJobDataMap().getString("url"));
        assertInstanceOf(CronTrigger.class, trigger);
        CronTrigger cron = (CronTrigger) trigger;
        assertEquals("0 0 2 ? * SUN", cron.getCronExpression());
        assertEquals("Asia/Ho_Chi_Minh", cron.getTimeZone().getID());
    }
}
