package com.delivera.data.fms.service.solver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

import com.delivera.client.config.properties.DeliveraProperties;
import com.delivera.client.core.HttpMicroserviceClient;
import com.delivera.client.core.SmartMicroserviceClient;
import com.delivera.client.exception.ClientException;
import com.delivera.client.exception.ServerException;
import com.delivera.data.fms.dto.solver.info.TypeSolver;
import com.delivera.data.fms.dto.solver.request.RoutingRequest;
import com.delivera.data.fms.dto.solver.request.RoutingResponse;
import com.delivera.data.fms.dto.solver.validation.SolverValidationReport;
import com.delivera.data.fms.dto.solver.validation.ValidationIssue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * El gateway responde 422 con un informe de validacion cuando el solver no puede
 * resolver el problema (DI-20). El cliente tiene que convertirlo en un error con
 * los motivos, no en una respuesta vacia.
 */
class SolverClientTest {

    private static final String REPORT = """
            {"solverType":"GENETIC","solvable":false,
             "errors":[{"code":"PARAMETER_OUT_OF_RANGE","message":"Parameter 'populationSize' of solver GENETIC is 5 but minimum is 10"}],
             "warnings":[{"code":"PARAMETER_UNKNOWN","message":"Solver GENETIC does not declare parameter 'foo'; it will be ignored"}],
             "engine":null}
            """;

    private final AtomicInteger calls = new AtomicInteger();

    private HttpServer gateway;

    @AfterEach
    void stop() {
        if (gateway != null) {
            gateway.stop(0);
        }
    }

    @Test
    void solveRejectedBySolverThrowsTheReasons() throws IOException {
        SolverClient client = clientAnswering(422, REPORT);

        assertThatThrownBy(() -> client.solve(request()))
                .isInstanceOfSatisfying(SolverRejectedException.class, ex -> {
                    assertThat(ex.report().solvable()).isFalse();
                    assertThat(ex.report().errors()).containsExactly(new ValidationIssue(
                            "PARAMETER_OUT_OF_RANGE",
                            "Parameter 'populationSize' of solver GENETIC is 5 but minimum is 10"));
                    assertThat(ex.report().warnings()).extracting(ValidationIssue::code)
                            .containsExactly("PARAMETER_UNKNOWN");
                    assertThat(ex.getMessage()).contains("minimum is 10");
                });
    }

    @Test
    void unprocessableBodyThatIsNotAReportKeepsTheClientError() throws IOException {
        // Un motor que rechaza con 422 llega reenviado con otra forma de cuerpo.
        SolverClient client = clientAnswering(422,
                "{\"status\":422,\"error\":\"Unprocessable Entity\",\"message\":\"bad input\"}");

        assertThatThrownBy(() -> client.solve(request()))
                .isInstanceOfSatisfying(ClientException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(422));
    }

    @Test
    void otherClientErrorsAreNotSwallowed() throws IOException {
        SolverClient client = clientAnswering(404,
                "{\"status\":404,\"error\":\"Not Found\",\"message\":\"Solver not available\"}");

        assertThatThrownBy(() -> client.solve(request()))
                .isInstanceOfSatisfying(ClientException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(404));
    }

    @Test
    void solvedProblemReturnsItsRoutes() throws IOException {
        SolverClient client = clientAnswering(200, """
                {"problemId":"p","status":"SUCCESS","solverUsed":"GREEDY",
                 "totalCost":12.5,"computationTimeMs":3,"routes":[]}
                """);

        RoutingResponse response = client.solve(request());

        assertThat(response.status()).isEqualTo("SUCCESS");
        assertThat(response.totalCost()).isEqualTo(12.5);
    }

    @Test
    void validateReturnsTheReportWithTheEngineAnalysis() throws IOException {
        SolverClient client = clientAnswering("/api/v1/fms/routing/validate", 200, """
                {"solverType":"QISKIT","solvable":true,"errors":[],
                 "warnings":[{"code":"QUANTUM_NOT_VIABLE","message":"it will be solved with the classical fallback (PyVRP)"}],
                 "engine":{"analysis":{"is_viable":false,"features":{"capacity_tightness":0.95}}}}
                """);

        SolverValidationReport report = client.validate(request());

        assertThat(report.solvable()).isTrue();
        assertThat(report.warnings()).extracting(ValidationIssue::code).containsExactly("QUANTUM_NOT_VIABLE");
        assertThat(report.engine()).containsKey("analysis");
    }

    @Test
    void validateOfASolverSwitchedOffIsAClientError() throws IOException {
        SolverClient client = clientAnswering("/api/v1/fms/routing/validate", 404,
                "{\"status\":404,\"error\":\"Not Found\",\"message\":\"Solver not available\"}");

        assertThatThrownBy(() -> client.validate(request()))
                .isInstanceOfSatisfying(ClientException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(404));
    }

    @ParameterizedTest
    @CsvSource({
            "QISKIT,1560000",
            "DWAVE,360000",
            "HGS,360000",
            "ANNEALING,360000",
            "GENETIC,360000",
            "GREEDY,360000",
            "RANDOM,360000"
    })
    void solveWaitsLongerThanTheGateway(TypeSolver solver, int expectedMs) {
        SolverClient client = new SolverClient(null, new ObjectMapper());

        assertThat(client.getSolverTimeout(request(solver))).isEqualTo(expectedMs);
    }

    @Test
    void gatewayTimeoutIsAnErrorAndDoesNotRunTheSolverAgain() throws IOException {
        // El gateway corta antes que este cliente y responde 503 con el motor que ha fallado.
        SolverClient client = clientAnswering(503,
                "{\"status\":503,\"error\":\"Service Unavailable\",\"message\":\"Failed to communicate with HGS engine\"}");

        assertThatThrownBy(() -> client.solve(request()))
                .isInstanceOfSatisfying(ServerException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(503);
                    assertThat(ex.getBody()).contains("HGS engine");
                });
        assertThat(calls).hasValue(1);
    }

    private SolverClient clientAnswering(int status, String body) throws IOException {
        return clientAnswering("/api/v1/fms/routing/solve", status, body);
    }

    private SolverClient clientAnswering(String path, int status, String body) throws IOException {
        gateway = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        gateway.createContext(path, exchange -> {
            calls.incrementAndGet();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        gateway.start();

        SmartMicroserviceClient http = new SmartMicroserviceClient(
                new HttpMicroserviceClient(WebClient.builder()), null, new DeliveraProperties());
        SolverClient client = new SolverClient(http, new ObjectMapper());
        ReflectionTestUtils.setField(client, "fmsRoutingBaseUrl",
                "http://localhost:" + gateway.getAddress().getPort());
        return client;
    }

    private static RoutingRequest request() {
        return request(TypeSolver.GREEDY);
    }

    private static RoutingRequest request(TypeSolver solver) {
        return new RoutingRequest("p", List.of(), List.of(), List.of(), new double[0][0],
                solver, Map.of());
    }
}
