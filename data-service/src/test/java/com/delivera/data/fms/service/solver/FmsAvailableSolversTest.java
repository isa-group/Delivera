package com.delivera.data.fms.service.solver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.delivera.data.fms.dto.solver.info.ParameterType;
import com.delivera.data.fms.dto.solver.info.SolverCatalog;
import com.delivera.data.fms.dto.solver.info.SolverInfo;
import com.delivera.data.fms.dto.solver.info.SolverParameter;
import com.delivera.data.fms.dto.solver.info.SolverStatus;
import com.delivera.data.fms.dto.solver.info.SolverSummary;
import com.delivera.data.fms.dto.solver.info.TypeSolver;
import com.delivera.data.fms.service.space.FmsSpaceOrchestrator;

/** Lo que recibe la web en GET /available/solvers. */
@ExtendWith(MockitoExtension.class)
class FmsAvailableSolversTest {

    private static final String ORG = "org-1";

    @Mock
    private SolverClient solverClient;

    @Mock
    private FmsSpaceOrchestrator fmsSpace;

    @InjectMocks
    private FmsAvailableSolvers availableSolvers;

    @Test
    void parametersArriveAsTheGatewayPublishesThem() {
        SolverParameter seed = new SolverParameter("seed", "Random generator seed",
                ParameterType.INTEGER, null, 0.0, 100.0, false, null);
        SolverParameter strategy = new SolverParameter("vehicleStrategy", "Work assignment",
                ParameterType.ENUM, "hybrid", null, null, false, List.of("load", "hybrid"));
        catalog(solver(TypeSolver.HGS, SolverStatus.UP, seed, strategy),
                solver(TypeSolver.GREEDY, SolverStatus.UP));
        contracted("hgs", "greedy");

        assertThat(availableSolvers.getAvailableSolvers(ORG))
                .extracting(SolverSummary::getSolver, SolverSummary::getParameters)
                .containsExactly(
                        tuple(TypeSolver.HGS, List.of(seed, strategy)),
                        tuple(TypeSolver.GREEDY, List.of()));
    }

    @Test
    void onlyASolverThatIsUpIsActive() {
        catalog(solver(TypeSolver.HGS, SolverStatus.UP),
                solver(TypeSolver.QISKIT, SolverStatus.DOWN),
                solver(TypeSolver.DWAVE, SolverStatus.UNKNOWN));
        contracted("hgs", "qiskit", "dwave");

        assertThat(availableSolvers.getAvailableSolvers(ORG))
                .extracting(SolverSummary::getSolver, SolverSummary::isActive)
                .containsExactly(
                        tuple(TypeSolver.HGS, true),
                        tuple(TypeSolver.QISKIT, false),
                        tuple(TypeSolver.DWAVE, false));
    }

    @Test
    void onlyAContractedSolverIsOwn() {
        catalog(solver(TypeSolver.HGS, SolverStatus.UP), solver(TypeSolver.GREEDY, SolverStatus.UP));
        contracted("hgs");

        assertThat(availableSolvers.getAvailableSolvers(ORG))
                .extracting(SolverSummary::getSolver, SolverSummary::isOwn)
                .containsExactly(tuple(TypeSolver.HGS, true), tuple(TypeSolver.GREEDY, false));
    }

    private void catalog(SolverInfo... solvers) {
        when(solverClient.getSolverCatalog(true)).thenReturn(SolverCatalog.of(List.of(solvers)));
    }

    private void contracted(String... solvers) {
        when(fmsSpace.geUserSolvers(ORG)).thenReturn(Set.of(solvers));
    }

    private static SolverInfo solver(TypeSolver type, SolverStatus status, SolverParameter... parameters) {
        return new SolverInfo(type, type.name(), "", "", "", "1.0.0", true, List.of(parameters), status);
    }
}
