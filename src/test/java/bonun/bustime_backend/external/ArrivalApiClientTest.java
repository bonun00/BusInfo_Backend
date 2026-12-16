package bonun.bustime_backend.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;


class ArrivalApiClientTest {

	private final RestTemplate restTemplate = new RestTemplate();
	private final ArrivalApiClient client = new ArrivalApiClient(restTemplate, new ObjectMapper(),
		mock(DailyCallCounter.class), "key", "http://localhost", "38320", new String[] {"113", "250"});

	// 미등록 키로 실제 호출했을 때 받은 응답 (HTTP 403)
	private static final String UNREGISTERED_KEY_ERROR = "{\"OpenAPI_ServiceResponse\":{\"cmmMsgHeader\":{"
		+ "\"errMsg\":\"SERVICE_KEY_IS_NOT_REGISTERED_ERROR\",\"returnAuthMsg\":\"등록되지 않은 서비스키\","
		+ "\"returnReasonCode\":\"30\"}}}";

	private static String response(String items) {
		return "{\"response\":{\"header\":{\"resultCode\":\"00\"},\"body\":{\"items\":" + items + "}}}";
	}

	private static String item(String routeNo, int arrTime, int stations) {
		return "{\"nodeid\":\"N1\",\"nodenm\":\"정류장\",\"routeid\":\"R" + routeNo + "\",\"routeno\":\"" + routeNo
			+ "\",\"routetp\":\"농어촌버스\",\"vehicletp\":\"일반차량\",\"arrtime\":" + arrTime
			+ ",\"arrprevstationcnt\":" + stations + "}";
	}

	@Test
	void 배열_응답에서_113번과_250번_노선만_남긴다() throws Exception {
		String body = response("{\"item\":[" + item("113-1", 300, 5) + "," + item("11", 100, 1) + ","
			+ item("250", 900, 12) + "]}");

		List<ArrivalItem> items = client.parse(body);

		assertThat(items).extracting(ArrivalItem::routeNo).containsExactly("113-1", "250");
		assertThat(items.get(0).arrTime()).isEqualTo(300);
		assertThat(items.get(0).arrPrevStationCnt()).isEqualTo(5);
		assertThat(items.get(0).nodeId()).isEqualTo("N1");
	}

	@Test
	void 결과가_한_건이면_객체로_와도_파싱한다() throws Exception {
		List<ArrivalItem> items = client.parse(response("{\"item\":" + item("250", 120, 2) + "}"));

		assertThat(items).hasSize(1);
		assertThat(items.get(0).routeNo()).isEqualTo("250");
	}

	@Test
	void 결과가_없으면_빈_목록을_돌려준다() throws Exception {
		assertThat(client.parse(response("\"\""))).isEmpty();
	}

	@Test
	void 제공기관_에러코드면_예외를_던진다() {
		String body = "{\"response\":{\"header\":{\"resultCode\":\"99\","
			+ "\"resultMsg\":\"INVALID_REQUEST_PARAMETER_ERROR\"}}}";

		assertThatThrownBy(() -> client.parse(body))
			.isInstanceOf(PublicApiException.class)
			.satisfies(e -> assertThat(((PublicApiException) e).isFatal()).isFalse());
	}

	@Test
	void 포털_에러가_4xx로_오면_본문의_에러코드로_예외를_던진다() {
		MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
		server.expect(requestTo(Matchers.startsWith("http://localhost/")))
			.andRespond(withStatus(HttpStatus.FORBIDDEN)
				.contentType(MediaType.APPLICATION_JSON)
				.body(UNREGISTERED_KEY_ERROR));

		assertThatThrownBy(() -> client.fetch("N1"))
			.isInstanceOf(PublicApiException.class)
			.satisfies(e -> {
				PublicApiException ex = (PublicApiException) e;
				assertThat(ex.code()).isEqualTo("30");
				assertThat(ex.isFatal()).isTrue();
			});
		server.verify();
	}

	@Test
	void 포털_에러가_200으로_와도_에러코드로_예외를_던진다() {
		assertThatThrownBy(() -> client.parse(UNREGISTERED_KEY_ERROR))
			.isInstanceOf(PublicApiException.class)
			.satisfies(e -> assertThat(((PublicApiException) e).code()).isEqualTo("30"));
	}

	@Test
	void JSON이_아니면_예외를_던진다() {
		assertThatThrownBy(() -> client.parse("<error>SERVICE ERROR</error>"))
			.isInstanceOf(PublicApiException.class)
			.satisfies(e -> assertThat(((PublicApiException) e).code()).isEqualTo("NOT_JSON"));
	}

	@Test
	void 빈_응답이면_예외를_던진다() {
		assertThatThrownBy(() -> client.parse("")).isInstanceOf(PublicApiException.class);
	}
}
