package bonun.bustime_backend.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import bonun.bustime_backend.alert.Notifier;
import bonun.bustime_backend.alert.RefreshHealthMonitor;
import bonun.bustime_backend.config.BusProperties;
import bonun.bustime_backend.external.DailyCallCounter;
import bonun.bustime_backend.service.ArrivalService;
import bonun.bustime_backend.service.ArrivalService.RefreshResult;
import bonun.bustime_backend.service.PollSchedule;

class ArrivalRefreshSchedulerTest {

	// 2026-08-25 10:00 (한국 시간)
	private final MutableClock clock = new MutableClock(Instant.parse("2026-08-25T01:00:00Z"));
	private final ArrivalService arrivalService = mock(ArrivalService.class);
	private final DailyCallCounter callCounter = mock(DailyCallCounter.class);
	private final ExecutorService executor = Executors.newFixedThreadPool(6);
	private final PollSchedule pollSchedule = new PollSchedule();

	@BeforeEach
	void setUp() {
		when(arrivalService.refresh(anyString())).thenReturn(RefreshResult.UNCHANGED);
		when(callCounter.limitReached(anyLong())).thenReturn(false);
	}

	@AfterEach
	void tearDown() {
		executor.shutdownNow();
	}

	private ArrivalRefreshScheduler scheduler(boolean enabled, int stopCount) {
		List<BusProperties.Stop> stops = IntStream.rangeClosed(1, stopCount)
			.mapToObj(i -> new BusProperties.Stop("정류장" + i, "NODE" + i))
			.toList();
		BusProperties.Scheduler config = new BusProperties.Scheduler(enabled, Duration.ofSeconds(60), 6,
			"Asia/Seoul", "06:00", "23:00", 400_000, Duration.ofSeconds(120), Duration.ofSeconds(300), Duration.ofSeconds(10));
		return new ArrivalRefreshScheduler(arrivalService, callCounter, new BusProperties(config, stops), clock,
			executor, mock(RefreshHealthMonitor.class), mock(Notifier.class), pollSchedule);
	}

	@Test
	void 다른_곳에서_조회_중인_정류장은_건너뛴다() {
		ArrivalRefreshScheduler scheduler = scheduler(true, 3);
		assertThat(pollSchedule.tryStartFirstPoll("NODE1")).isTrue();

		scheduler.tick();

		verify(arrivalService, never()).refresh("NODE1");
		verify(arrivalService, times(2)).refresh(anyString());
	}

	@Test
	void 사용자_요청이_먼저_조회한_정류장은_조회_주기가_지나야_다시_조회한다() {
		ArrivalRefreshScheduler scheduler = scheduler(true, 3);
		assertThat(pollSchedule.tryStartFirstPoll("NODE1")).isTrue();
		pollSchedule.finish("NODE1", clock.instant().plus(Duration.ofSeconds(60)));

		scheduler.tick();
		verify(arrivalService, never()).refresh("NODE1");

		clock.advance(Duration.ofSeconds(60));
		scheduler.tick();
		verify(arrivalService, times(1)).refresh("NODE1");
	}

	@Test
	void 조회가_끝나면_다음_회차에_다시_고를_수_있다() {
		ArrivalRefreshScheduler scheduler = scheduler(true, 1);
		scheduler.tick();

		assertThat(pollSchedule.tryStart("NODE1")).isTrue();
	}

	@Test
	void 한_회차에_최대_6개만_호출하고_나머지는_다음_회차로_넘긴다() {
		ArrivalRefreshScheduler scheduler = scheduler(true, 10);

		scheduler.tick();
		verify(arrivalService, times(6)).refresh(anyString());

		clock.advance(Duration.ofSeconds(5));
		scheduler.tick();
		verify(arrivalService, times(10)).refresh(anyString());

		clock.advance(Duration.ofSeconds(5));
		scheduler.tick();
		verify(arrivalService, times(10)).refresh(anyString());
	}

	@Test
	void 정류장마다_조회_주기가_지나면_다시_호출한다() {
		ArrivalRefreshScheduler scheduler = scheduler(true, 3);

		scheduler.tick();
		clock.advance(Duration.ofSeconds(59));
		scheduler.tick();
		verify(arrivalService, times(3)).refresh(anyString());

		clock.advance(Duration.ofSeconds(1));
		scheduler.tick();
		verify(arrivalService, times(6)).refresh(anyString());
		verify(arrivalService, times(2)).refresh("NODE1");
	}

	@Test
	void 실패한_정류장은_조회_주기를_기다리지_않고_10초_뒤에_다시_호출한다() {
		when(arrivalService.refresh("NODE1")).thenReturn(RefreshResult.FAILED, RefreshResult.UNCHANGED);
		ArrivalRefreshScheduler scheduler = scheduler(true, 2);

		scheduler.tick();
		clock.advance(Duration.ofSeconds(9));
		scheduler.tick();
		verify(arrivalService, times(1)).refresh("NODE1");

		clock.advance(Duration.ofSeconds(1));
		scheduler.tick();
		verify(arrivalService, times(2)).refresh("NODE1");
		// 성공한 정류장은 그대로 조회 주기를 기다린다
		verify(arrivalService, times(1)).refresh("NODE2");

		// 다시 성공했으니 이후로는 조회 주기를 따른다
		clock.advance(Duration.ofSeconds(59));
		scheduler.tick();
		verify(arrivalService, times(2)).refresh("NODE1");
	}

	@Test
	void 꺼져_있으면_호출하지_않는다() {
		scheduler(false, 3).tick();

		verify(arrivalService, never()).refresh(anyString());
	}

	@Test
	void 운영_시간이_아니면_호출하지_않는다() {
		clock.set(Instant.parse("2026-08-25T14:30:00Z")); // 23:30 (한국 시간)

		scheduler(true, 3).tick();

		verify(arrivalService, never()).refresh(anyString());
	}

	@Test
	void 일일_호출_한도에_도달하면_호출하지_않는다() {
		Mockito.reset(callCounter);
		when(callCounter.limitReached(anyLong())).thenReturn(true);

		scheduler(true, 3).tick();

		verify(arrivalService, never()).refresh(anyString());
	}

	private static final class MutableClock extends Clock {

		private Instant instant;

		private MutableClock(Instant instant) {
			this.instant = instant;
		}

		void advance(Duration duration) {
			instant = instant.plus(duration);
		}

		void set(Instant instant) {
			this.instant = instant;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return Clock.fixed(instant, zone);
		}

		@Override
		public Instant instant() {
			return instant;
		}
	}
}
