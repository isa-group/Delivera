package com.delivera.data.fms.service.matrix;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.delivera.data.fms.dto.solver.context.RoutingContext;
import com.delivera.data.fms.dto.solver.data.Coordinates;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class MatrixContextEnricher {
    
    private final MatrixFactory matrixFactory;

    public RoutingContext enrich(RoutingContext context) {

        if (!context.isBuildMatrix())  {
            return context;
        }

        List<Coordinates> coordinates =
            new ArrayList<>(
                context.getDepots()
            );

        coordinates.addAll(
            context.getCustomers()
        );

        double[][] matrix =
            matrixFactory
                .get(context.getMatrixType())
                .build(coordinates);

        context.setMatrix(matrix);

        return context;
    }
}