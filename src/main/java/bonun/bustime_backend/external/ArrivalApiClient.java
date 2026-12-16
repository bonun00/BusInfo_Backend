package bonun.bustime_backend.external;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * 공공데이터포털(TAGO) 정류소별 도착 예정 정보 API를 호출하고 응답을 파싱한다.
 *
 * 응답은 JSON(_type=json)만 받는다. 에러는 두 가지 모양으로 온다.
 * - 포털 에러(키·한도·IP 문제): OpenAPI_ServiceResponse.cmmMsgHeader.returnReasonCode, 보통 4xx 상태와 함께 온다
 * - 제공기관 에러: 정상 응답 구조의 response.header.resultCode가 00이 아니다
 */
@Component
@Slf4j
public class ArrivalApiClient {

	private static final String PATH = "/getSttnAcctoArvlPrearngeInfoList";

	private final RestTemplate restTemplate;
	private final ObjectMapper objectMapper;
	private final DailyCallCounter callCounter;
	private final String serviceKey;
	private final String baseUrl;
	private final String cityCode;
	private final List<String> routePrefixes;

	public ArrivalApiClient(
		RestTemplate restTemplate,
		ObjectMapper objectMapper,
		DailyCallCounter callCounter,
		@Value("${public-api.service-key}") String serviceKey,
		@Value("${public-api.base-url}") String baseUrl,
		@Value("${public-api.city-code}") String cityCode,
		@Value("${public-api.route-prefixes}") String[] routePrefixes
	) {
		this.restTemplate = restTemplate;
		this.objectMapper = objectMapper;
		this.callCounter = callCounter;
		this.serviceKey = serviceKey;
		this.baseUrl = baseUrl;
		this.cityCode = cityCode;
		this.routePrefixes = List.of(routePrefixes);
	}

	// 설정한 노선만 반환한다. 호출이나 파싱에 실패하면 예외를 던진다.
	public List<ArrivalItem> fetch(String nodeId) {
		URI uri = UriComponentsBuilder
			.fromUriString(baseUrl + PATH)
			.queryParam("serviceKey", serviceKey)
			.queryParam("pageNo", 1)
			.queryParam("numOfRows", 100)
			.queryParam("_type", "json")
			.queryParam("cityCode", cityCode)
			.queryParam("nodeId", nodeId)
			.build(true)
			.toUri();

		// serviceKey가 들어 있는 URI는 로그에 남기지 않는다
		log.debug("외부 API 요청: nodeId={}", nodeId);
		callCounter.increment();

		String body;
		try {
			body = restTemplate.getForObject(uri, String.class);
		} catch (HttpStatusCodeException e) {
			// 포털 에러는 4xx 상태로 오므로, 본문에서 에러 코드를 읽어 원인을 알 수 있게 한다
			PublicApiException portalError = portalError(e.getResponseBodyAsString());
			throw portalError != null ? portalError : e;
		}
		return parse(body);
	}

	List<ArrivalItem> parse(String body) {
		if (body == null || body.isBlank()) {
			throw new PublicApiException("EMPTY", "빈 응답");
		}

		JsonNode root = readJson(body);
		if (root == null) {
			throw new PublicApiException("NOT_JSON", "JSON이 아닌 응답");
		}

		PublicApiException portalError = portalError(root);
		if (portalError != null) {
			throw portalError;
		}

		JsonNode response = root.path("response");
		JsonNode header = response.path("header");
		String resultCode = header.path("resultCode").asText();
		if (!"00".equals(resultCode)) {
			throw new PublicApiException(resultCode, header.path("resultMsg").asText());
		}

		JsonNode itemsNode = response.path("body").path("items").path("item");

		// 결과가 한 건이면 배열이 아니라 객체로, 없으면 빈 문자열로 온다
		List<JsonNode> nodes = new ArrayList<>();
		if (itemsNode.isArray()) {
			itemsNode.forEach(nodes::add);
		} else if (itemsNode.isObject()) {
			nodes.add(itemsNode);
		}

		List<ArrivalItem> items = new ArrayList<>();
		for (JsonNode node : nodes) {
			String routeNo = node.path("routeno").asText();
			if (isTargetRoute(routeNo)) {
				items.add(new ArrivalItem(
					node.path("nodeid").asText(),
					node.path("nodenm").asText(),
					node.path("routeid").asText(),
					routeNo,
					node.path("routetp").asText(),
					node.path("vehicletp").asText(),
					node.path("arrtime").asInt(),
					node.path("arrprevstationcnt").asInt()
				));
			}
		}
		return items;
	}

	// 노선 번호는 "113-1"처럼 지선 번호가 붙어서 오므로 앞부분으로 비교한다
	private boolean isTargetRoute(String routeNo) {
		return routePrefixes.stream().anyMatch(routeNo::startsWith);
	}

	private PublicApiException portalError(String body) {
		JsonNode root = readJson(body);
		return root == null ? null : portalError(root);
	}

	private static PublicApiException portalError(JsonNode root) {
		JsonNode header = root.path("OpenAPI_ServiceResponse").path("cmmMsgHeader");
		if (header.isMissingNode()) {
			return null;
		}
		return new PublicApiException(header.path("returnReasonCode").asText("UNKNOWN"),
			header.path("returnAuthMsg").asText());
	}

	private JsonNode readJson(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readTree(body);
		} catch (JsonProcessingException e) {
			return null;
		}
	}
}
