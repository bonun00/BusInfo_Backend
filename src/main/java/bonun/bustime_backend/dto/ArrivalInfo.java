package bonun.bustime_backend.dto;

/**
 * 클라이언트에 내려주는 도착 정보.
 *
 * @param arrTime  공공 API가 준 남은 시간(초). 조회 시점 기준이라 그대로 쓰면 시간이 지날수록 틀어진다
 * @param expireAt 서버가 계산한 도착 예정 시각(epoch ms). 클라이언트는 이 값으로 남은 시간을 직접 계산한다
 */
public record ArrivalInfo(
	String nodeId,
	String nodeNm,
	String routeId,
	String routeNo,
	String routeTp,
	String vehicleTp,
	int arrTime,
	int arrPrevStationCnt,
	long expireAt
) {
}
