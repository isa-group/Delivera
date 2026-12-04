package com.delivera.data.fms.service.dataProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;


import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.delivera.data.fms.dto.solver.Instance.InstanceDetail;
import com.delivera.data.fms.dto.solver.context.RoutingContext;
import com.delivera.data.fms.dto.solver.context.RoutingSource;
import com.delivera.data.fms.dto.solver.context.RoutingStage;
import com.delivera.data.fms.dto.solver.data.CustomerDto;
import com.delivera.data.fms.dto.solver.data.DepotDto;
import com.delivera.data.fms.dto.solver.data.VehicleProjection;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class BenchmarkRoutingContextProvider implements RoutingContextProvider {

    private final RestClient fmsRoutingClient;

    @Override
    public RoutingSource source() {
        return RoutingSource.BENCHMARK;
    }

    @Override
    public RoutingContext enrich(RoutingContext context) {
        RoutingContext newContext = context;
        if (RoutingStage.ALL.equals(context.getStage())) {
            newContext = getNotClusteredContext(newContext);
        } else if (RoutingStage.SUBSET.equals(context.getStage())) {
            newContext = getClusteredContext(newContext);
        } else {
            throw new IllegalArgumentException(
                "No RoutingStage registered for type: " + context.getStage()
            );
        }

       return newContext;
    }


    private RoutingContext getNotClusteredContext(RoutingContext context) {
        String name = context.getInstanceId();
    
        InstanceDetail detail = fmsRoutingClient.get()
                .uri("/api/v1/fms/instances/"+name)
                .retrieve()
                .body(InstanceDetail.class);

        List<DepotDto> depots = detail.depots();
        List<CustomerDto> customers = detail.customers();
        List<VehicleProjection> vehicles = detail.vehicles();
        
        

        context.setVehicles(vehicles);
        context.setDepots(depots);
        context.setCustomers(customers);


        return context;
    }

    private RoutingContext getClusteredContext(RoutingContext context) {
        Set<String> depots = context.getBenchmarkDepotIds();
        Set<String> clients = context.getBenchmarkCustomerIds(); 

        context = getNotClusteredContext(context);
         

        Integer index = 0;

        List<VehicleProjection> vehicles = context.getVehicles()
        .stream()
        .filter(vehicle -> depots.contains(vehicle.getStartDepotId()))
        .toList();

        List<DepotDto> depotDTOs = new  ArrayList<>();
        for (DepotDto depot: context.getDepots()) {
            if (depots.contains(depot.id())) {
                DepotDto newDepot = new  DepotDto(
                    depot.id(), 
                    depot.lat(), 
                    depot.lng(), 
                    index
                );
                depotDTOs.add(newDepot);
                index += 1; 
            }
        }

        List<CustomerDto> customerDTOs = new  ArrayList<>();

        for (CustomerDto customer: context.getCustomers()) {
            if (clients.contains(customer.id())) {
                CustomerDto newCustomer = new  CustomerDto(
                    customer.id(), 
                    customer.demand(),
                    customer.lat(), 
                    customer.lng(), 
                    index
                );
                customerDTOs.add(newCustomer);
                index += 1; 
            }
        }
        
        context.setVehicles(vehicles);
        context.setDepots(depotDTOs);
        context.setCustomers(customerDTOs);


        return context;
    }

    @Override
    public void validate(RoutingContext context) throws IllegalArgumentException {
        List<String> errors = new ArrayList<>();
        String reference = "BENCHMARK CONTEXT PROVIDER";
        
        if (context.getInstanceId() == null) {
            errors.add(reference+": AN INSTANCE ID IS REQUIRED");
        }

        if (context.getStage() == null) {
            errors.add(reference+":STAGE IS REQUIRED");
        }
        
        boolean subsetStage = RoutingStage.SUBSET.equals(context.getStage());
        boolean hasDepots = context.getBenchmarkDepotIds() != null;
        boolean hasCustomers = context.getBenchmarkCustomerIds() != null;

        if (subsetStage && !hasDepots) {
            errors.add(reference+": DEPOT IDS MUST NOT BE NULL");
        }

        if (subsetStage && !hasCustomers) {
            errors.add(reference+": CUSTOMER IDS MUST NOT BE NULL");
        }

        if (errors.isEmpty()) return;

        throw new IllegalArgumentException(String.join(", ", errors));
    }

}  
