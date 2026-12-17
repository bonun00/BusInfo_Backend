package bonun.bustime_backend.scheduler;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import bonun.bustime_backend.alert.Notifier;
import bonun.bustime_backend.alert.RefreshHealthMonitor;
import bonun.bustime_backend.config.BusProperties;
import bonun.bustime_backend.external.DailyCallCounter;
import bonun.bustime_backend.service.ArrivalService;
import bonun.bustime_backend.service.ArrivalService.RefreshResult;
import bonun.bustime_backend.service.PollSchedule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 등록된 정류장을 poll-interval마다 한 번씩 조회해 도착 정보를 갱신한다.
 *
 * 공공 API를 주로 호출하는 곳이다. (예외: 서버가 켜진 뒤 처음 요청된 정류장은 ArrivalService가 한 번 직접 조회한다)
 * tick마다 조회할 차례가 된 정류장을 오래 기다린 순서로 최대 max-calls-per-tick개 골라 동시에 호출한다.
 * 한꺼번에 몰리지 않도록 나눠 부르기 때문에, 처음이나 운영 시간이 다시 시작될 때도 자연스럽게 분산된다.
 * 조회 시각은 PollSchedule에 기록해 사용자 요청의 첫 조회와 공유한다. 다른 곳에서 조회 중인 정류장은 건너뛴다.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ArrivalRefreshScheduler {

	private static final Duration SUMMARY_INTERVAL = Duration.ofMinutes(5);
	private static final long TASK_TIMEOUT_SECONDS = 15;

	private final ArrivalService arrivalService;
	private final DailyCallCounter callCounter;
	private final BusProperties properties;
	private final Clock clock;
	private final ExecutorService arrivalRefreshExecutor;
	private final RefreshHealthMonitor healthMonitor;
	private final Notifier notifier;
	private final PollSchedule pollSchedule;

	private int changed;
	private int unchanged;
	private int failed;
	private Instant lastSummaryAt;
	private boolean limitWarned;

	@Scheduled(fixedDelayString = "${bus.scheduler.tick:PT5S}")
	public void tick() {
		BusProperties.Scheduler config = properties.scheduler();
		if (!config.isActive(clock)) {
			healthMonitor.pause();
			return;
		}
		healthMonitor.resume();
		if (callCounter.limitReached(config.dailyCallLimit())) {
			if (!limitWarned) {
				log.warn("공공 API 일일 호출 수가 {}회에 도달해 스케줄러를 멈춥니다", config.dailyCallLimit());
				notifier.send("🚨 [BuStory] 공공 API 일일 호출 수가 " + config.dailyCallLimit() + "회에 도달해 스케줄러를 멈췄습니다");
				limitWarned = true;
			}
			return;
		}
		limitWarned = false;

		Instant now = clock.instant();
		// 조회할 차례가 된 정류장을 오래 기다린 순서로 고른다. 사용자 요청이 조회 중인 정류장은 건너뛴다
		List<String> due = properties.nodeIds().stream()
			.filter(nodeId -> pollSchedule.isDue(nodeId, now))
			.sorted(Comparator.comparing(pollSchedule::nextPollAt))
			.limit(config.maxCallsPerTick())
			.filter(pollSchedule::tryStart)
			.toList();

		List<Future<RefreshResult>> futures = new ArrayList<>();
		for (String nodeId : due) {
			futures.add(arrivalRefreshExecutor.submit(() -> arrivalService.refresh(nodeId)));
		}

		for (int k = 0; k < due.size(); k++) {
			Instant next = now.plus(config.pollInterval());
			try {
				RefreshResult result = futures.get(k).get(TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
				record(result);
				if (result == RefreshResult.FAILED) {
					// 실패한 정류장은 조회 주기를 기다리지 않고 곧 다시 조회한다.
					next = clock.instant().plus(config.retryAfterFailure());
				}
			} catch (TimeoutException | ExecutionException e) {
				// 타임아웃은 작업이 아직 돌고 있을 수 있어 바로 다시 조회하지 않고 조회 주기를 기다린다
				futures.get(k).cancel(true);
				failed++;
				healthMonitor.recordFailure(due.get(k), e);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				for (int rest = k + 1; rest < due.size(); rest++) {
					pollSchedule.finish(due.get(rest), now.plus(config.pollInterval()));
				}
				return;
			} finally {
				pollSchedule.finish(due.get(k), next);
			}
		}

		healthMonitor.evaluate();
		logSummaryIfDue(now);
	}

	private void record(RefreshResult result) {
		switch (result) {
			case CHANGED -> changed++;
			case UNCHANGED -> unchanged++;
			case FAILED -> failed++;
		}
	}

	private void logSummaryIfDue(Instant now) {
		if (lastSummaryAt == null) {
			lastSummaryAt = now;
			return;
		}
		if (Duration.between(lastSummaryAt, now).compareTo(SUMMARY_INTERVAL) < 0) {
			return;
		}
		log.info("스케줄러 요약 (최근 {}분): 변경 {}건, 그대로 {}건, 실패 {}건, 오늘 공공 API 호출 {}회",
			SUMMARY_INTERVAL.toMinutes(), changed, unchanged, failed, callCounter.todayCount());
		changed = 0;
		unchanged = 0;
		failed = 0;
		lastSummaryAt = now;
	}
}
