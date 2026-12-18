package com.onze.api.match;

import java.time.Instant;
import java.util.UUID;

import com.onze.api.IntegrationTestSupport;
import com.onze.api.group.GroupDeletionNotice;
import com.onze.api.group.GroupDeletionNoticeRepository;
import com.onze.api.user.User;
import com.onze.api.user.UserRepository;
import com.zaxxer.hikari.HikariDataSource;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "security.jwt.secret=background-work-integration-test-secret-at-least-32-bytes",
        "notifications.expo.enabled=false",
        "matches.processing.initial-delay-ms=3600000",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
class BackgroundWorkIntegrationTest extends IntegrationTestSupport {

    @Autowired BackgroundWorkSignal signal;
    @Autowired MatchBackgroundTasks tasks;
    @Autowired BackgroundWorkPlanner planner;
    @Autowired GroupDeletionNoticeRepository notices;
    @Autowired MatchNotificationJobRepository jobs;
    @Autowired UserRepository users;
    @Autowired PlatformTransactionManager transactions;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired HikariDataSource dataSource;
    @Autowired MockMvc mvc;

    @Test
    void entityChangesWakeTheWorkerOnlyAfterSuccessfulCommit() {
        notices.deleteAll();
        User user = users.save(new User(UUID.randomUUID() + "@example.test", "test-hash", "Test"));
        TransactionTemplate tx = new TransactionTemplate(transactions);
        long before = signal.revision();
        Instant scheduled = Instant.parse("2026-12-18T12:00:00Z");
        tx.executeWithoutResult(status -> {
            notices.saveAndFlush(new GroupDeletionNotice(UUID.randomUUID(), "Deleted group", user.getId(), scheduled));
            notices.saveAndFlush(new GroupDeletionNotice(UUID.randomUUID(), "Later group", user.getId(), scheduled.plusSeconds(120)));
            assertThat(signal.revision()).isEqualTo(before);
        });
        assertThat(signal.revision()).isEqualTo(before + 1);
        assertThat(notices.findNextPendingAttempt(MatchNotificationStatus.PENDING)).isEqualTo(scheduled);
        long committed = signal.revision();
        tx.executeWithoutResult(status -> {
            notices.saveAndFlush(new GroupDeletionNotice(UUID.randomUUID(), "Rolled back", user.getId(), Instant.now()));
            status.setRollbackOnly();
        });
        assertThat(signal.revision()).isEqualTo(committed);
    }

    @Test
    void pendingQueriesAndIdleTicksUseRealPostgresWithoutIdleSql() throws Exception {
        notices.deleteAll();
        jobs.deleteAll();
        assertThat(jobs.findNextPendingAttempt(MatchNotificationStatus.PENDING)).isNull();
        assertThat(notices.findNextPendingAttempt(MatchNotificationStatus.PENDING)).isNull();
        assertThat(planner.nextRunAfter(Instant.now())).isAfter(Instant.now());
        tasks.processMatchesAndNotifications();
        // A processing transaction can itself invalidate the plan once.
        tasks.processMatchesAndNotifications();
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        for (int tick = 0; tick < 10; tick++) {
            tasks.processMatchesAndNotifications();
            mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        }
        assertThat(statistics.getPrepareStatementCount()).isZero();
        assertThat(statistics.getConnectCount()).isZero();
        assertThat(dataSource.getMinimumIdle()).isZero();
        assertThat(dataSource.getKeepaliveTime()).isZero();
        assertThat(dataSource.getIdleTimeout()).isEqualTo(60000);
    }
}
