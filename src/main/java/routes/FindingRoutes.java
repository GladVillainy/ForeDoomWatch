package routes;

import controller.FindingController;
import io.javalin.apibuilder.EndpointGroup;
import security.entities.Roles;

import static io.javalin.apibuilder.ApiBuilder.*;

public class FindingRoutes {

    private final FindingController findingController;

    public FindingRoutes(FindingController findingController) {
        this.findingController = findingController;
    }

    public EndpointGroup getRoutes() {
        return () -> {
            get("/", findingController::getAll, Roles.USER);
            get("/{id}", findingController::getById, Roles.USER);
            put("/{id}/status", findingController::updateStatus, Roles.USER);

        };
    }
}