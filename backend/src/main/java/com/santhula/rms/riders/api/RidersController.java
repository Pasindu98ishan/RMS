package com.santhula.rms.riders.api;

import com.santhula.rms.api.generated.api.RidersApi;
import com.santhula.rms.api.generated.model.CreateRiderRequest;
import com.santhula.rms.api.generated.model.Rider;
import com.santhula.rms.api.generated.model.UpdateRiderRequest;
import com.santhula.rms.riders.service.RiderService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

/** Riders API (docs/api/paths/riders.yaml, P1-DEL-02). Not x-terminal. */
@RestController
public class RidersController implements RidersApi {

    private final RiderService riders;

    public RidersController(RiderService riders) {
        this.riders = riders;
    }

    @Override
    @PreAuthorize("hasAuthority('ORDER_VIEW')")
    public ResponseEntity<List<Rider>> listRiders(Boolean active) {
        return ResponseEntity.ok(riders.list(active).stream().map(RiderMapper::rider).toList());
    }

    @Override
    @PreAuthorize("hasAuthority('RIDER_LIST_MANAGE')")
    public ResponseEntity<Rider> createRider(CreateRiderRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(RiderMapper.rider(riders.create(req.getName(), req.getPhone(), req.getActive())));
    }

    @Override
    @PreAuthorize("hasAuthority('RIDER_LIST_MANAGE')")
    public ResponseEntity<Rider> updateRider(UUID riderId, UpdateRiderRequest req) {
        return ResponseEntity.ok(RiderMapper.rider(riders.update(riderId, req.getName(), req.getPhone(), req.getActive(), req.getVersion())));
    }
}
