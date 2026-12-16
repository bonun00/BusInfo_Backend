package bonun.bustime_backend.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import bonun.bustime_backend.dto.ArrivalInfo;
import bonun.bustime_backend.service.ArrivalService;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/bus")
@RequiredArgsConstructor
public class ArrivalController {

	private final ArrivalService arrivalService;

	// GET /bus?nodeId=TSB390000116 → 정류장의 도착 예정 버스 목록
	@GetMapping
	public List<ArrivalInfo> getArrivalInfo(@RequestParam String nodeId) {
		return arrivalService.getArrivalInfoByNodeId(nodeId);
	}
}
