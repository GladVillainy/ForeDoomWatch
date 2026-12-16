package restassured;

import config.HibernateTestConfig;
import controller.FindingController;
import controller.HostController;
import controller.SoftwareController;
import dao.FindingDAO;
import dao.HostDAO;
import dao.SoftwareDAO;
import dao.VulnerabilityDAO;
import entities.Finding;
import entities.Metrics;
import entities.Software;
import entities.Vulnerability;
import exceptions.ApiException;
import exceptions.EntityException;
import exceptions.ValidationException;
import io.javalin.Javalin;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import mapper.FindingMapper;
import mapper.HostMapper;
import mapper.NVDMapper;
import mapper.SoftwareMapper;
import org.junit.jupiter.api.*;
import routes.FindingRoutes;
import routes.HostRoutes;
import routes.SoftwareRoutes;
import security.controller.AccessController;
import security.controller.SecurityController;
import security.dao.UserDAO;
import security.routes.SecurityRoutes;
import utils.APIUtils;
import utils.Service;

import java.time.LocalDateTime;
import java.util.Map;

import static io.javalin.apibuilder.ApiBuilder.path;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class FindingRoutesTest {

    private final EntityManagerFactory emf = HibernateTestConfig.getEntityManagerFactory();
    private Javalin app;
    private String token;

    private HostDAO hostDAO;
    private SoftwareDAO softwareDAO;
    private VulnerabilityDAO vulnerabilityDAO;
    private FindingDAO findingDAO;

    @BeforeAll
    void startServer() {
        //forbindelse til test server
        SecurityController.getInstance(emf);

        //DAO
        hostDAO = new HostDAO(emf);
        softwareDAO = new SoftwareDAO(emf, Software.class);
        vulnerabilityDAO = new VulnerabilityDAO(emf);
        findingDAO = new FindingDAO(emf);
        UserDAO userDAO = new UserDAO(emf);

        //Mappers
        HostMapper hostMapper = new HostMapper();
        SoftwareMapper softwareMapper = new SoftwareMapper();
        FindingMapper findingMapper = new FindingMapper();

        //Service
        Service service = new Service(new APIUtils(), new NVDMapper(),
                softwareDAO, vulnerabilityDAO, findingDAO, null);

        //Controllere og routes
        HostController hostController = new HostController(hostDAO, hostMapper, userDAO);
        SoftwareController softwareController =
                new SoftwareController(softwareMapper,findingDAO, softwareDAO, userDAO, hostDAO, service, findingMapper);
        FindingController findingController =
                new FindingController(findingMapper, softwareDAO,hostDAO, findingDAO, userDAO);

        HostRoutes hostRoutes = new HostRoutes(hostController);
        SoftwareRoutes softwareRoutes = new SoftwareRoutes(softwareController);
        FindingRoutes findingRoutes = new FindingRoutes(findingController);
        SecurityRoutes securityRoutes = new SecurityRoutes();

        //Rest
        app = Javalin.create(config -> {
            config.router.contextPath = "/api";
            config.router.apiBuilder(() -> {
                path("/auth", securityRoutes.getRoutes());
                path("/hosts", () -> {
                    hostRoutes.getRoutes().addEndpoints();
                    path("/{hostId}/software", softwareRoutes.getHostScopedRoutes());
                });
                path("/software", softwareRoutes.getRoutes());
                path("/findings", findingRoutes.getRoutes());
            });
        });

        //token og roller
        AccessController accessController = new AccessController();
        app.beforeMatched(accessController::accessHandler);

        //Exceptions
        app.exception(ApiException.class, (e, ctx) -> {
            ctx.status(e.getCode());
            ctx.json(Map.of("msg", e.getMessage()));
        });
        app.exception(ValidationException.class, (e, ctx) -> {
            ctx.status(e.getCode());
            ctx.json(Map.of("msg", e.getMessage()));
        });
        app.exception(EntityException.class, (e, ctx) -> {
            ctx.status(e.getCode());
            ctx.json(Map.of("msg", e.getMessage()));
        });

        //Start test port
        app.start(7777);

        //Path til restAssured
        RestAssured.baseURI = "http://localhost";
        RestAssured.port = 7777;
        RestAssured.basePath = "/api";
    }

    @BeforeEach
    void delDatabase() {
        EntityManager em = emf.createEntityManager();

        //Clean tables
        em.getTransaction().begin();
        em.createQuery("DELETE FROM Finding").executeUpdate();
        em.createQuery("DELETE FROM Vulnerability").executeUpdate();
        em.createQuery("DELETE FROM Software").executeUpdate();
        em.createQuery("DELETE FROM Host").executeUpdate();
        em.createQuery("DELETE FROM User").executeUpdate();
        em.getTransaction().commit();
        em.close();

        token = given()
                .contentType(ContentType.JSON)
                .body(Map.of("username", "Lucas", "email", "a@b.dk", "password", "test"))
                .when()
                .post("/auth/register")
                .then()
                .statusCode(201)
                .extract()
                .path("token");
    }

    @AfterAll
    void shutdown() {
        app.stop();
    }

    //Helping methods

    private int createAHost(String name, String description) {
        return given()
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("hostname", name, "hostDescription", description))
                .when()
                .post("/hosts")
                .then()
                .statusCode(201)
                .extract()
                .path("id");
    }

    private int createASoftware(int hostId, String name, String vendor, String version) {
        return given()
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("softwareName", name, "vendor", vendor, "version", version))
                .when()
                .post("/hosts/{hostId}/software", hostId)
                .then()
                .statusCode(201)
                .extract()
                .path("softwareId");
    }

    private int createAFinding(int softwareId, String cveId, double cvssScore, String severity) {
        Software software = softwareDAO.read((long) softwareId);

        Metrics metrics = Metrics.builder()
                .cvssScore(cvssScore)
                .severity(severity)
                .build();

        Vulnerability vulnerability = Vulnerability.builder()
                .vulnerabilityId(cveId)
                .description("Test vulnerability " + cveId)
                .metrics(metrics)
                .build();

        vulnerabilityDAO.create(vulnerability);

        Finding finding = Finding.builder()
                .software(software)
                .vulnerability(vulnerability)
                .detectedAt(LocalDateTime.now())
                .build();

        Finding saved = findingDAO.create(finding);

        return saved.getFindingId().intValue();
    }

    private void setStatus(int findingId, String status) {
        given()
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", status))
                .when()
                .put("/findings/{id}/status", findingId)
                .then()
                .statusCode(200);
    }

    //Test

    //PUT status

    @Test
    void updateFindingStatus() {
        int hostid = createAHost("firewall", "U8");
        int softwareid = createASoftware(hostid, "opnsense", "opnsense", "23.1");
        int finding1 = createAFinding(softwareid, "CVE-2024-0001", 9.8, "CRITICAL");
        int finding2 = createAFinding(softwareid, "CVE-2024-0002", 3.1, "LOW");
        int finding3 = createAFinding(softwareid, "CVE-2024-0003", 5.0, "MEDIUM");

        //update, kun finding2
        given()
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "IN_PROGRESS"))
                .when()
                .put("/findings/{id}/status", finding2)
                .then()
                .statusCode(200)
                .body("status", equalTo("IN_PROGRESS"))
                .body("resolvedAt", nullValue());

        //fetch for tjek, kun finding2 er IN_PROGRESS
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("status", "IN_PROGRESS")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("size()", is(1))
                .body("findingId", contains(finding2));

        //de to andre er stadig OPEN
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("status", "OPEN")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("size()", is(2))
                .body("findingId", containsInAnyOrder(finding1, finding3));
    }

    @Test
    void updateFindingStatusToResolved() {
        int hostid = createAHost("firewall", "U8");
        int softwareid = createASoftware(hostid, "opnsense", "opnsense", "23.1");
        int finding1 = createAFinding(softwareid, "CVE-2024-0001", 9.8, "CRITICAL");
        int finding2 = createAFinding(softwareid, "CVE-2024-0002", 3.1, "LOW");
        int finding3 = createAFinding(softwareid, "CVE-2024-0003", 5.0, "MEDIUM");

        //update til resolved, resolvedAt skal sættes
        given()
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "RESOLVED"))
                .when()
                .put("/findings/{id}/status", finding2)
                .then()
                .statusCode(200)
                .body("status", equalTo("RESOLVED"))
                .body("resolvedAt", notNullValue());

        //fetch for tjek, kun finding2 er RESOLVED
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("status", "RESOLVED")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("size()", is(1))
                .body("findingId", contains(finding2));
    }

    @Test
    void updateFindingStatusWithoutStatus() {
        int hostid = createAHost("firewall", "U8");
        int softwareid = createASoftware(hostid, "opnsense", "opnsense", "23.1");
        int findingid = createAFinding(softwareid, "CVE-2024-0001", 9.8, "CRITICAL");

        //tom body, status mangler
        given()
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body("{}")
                .when()
                .put("/findings/{id}/status", findingid)
                .then()
                .statusCode(400);
    }

    @Test
    void updateStatusOnFindingThatDoesNotExist() {
        //id findes ikke
        given()
                .header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "IN_PROGRESS"))
                .when()
                .put("/findings/{id}/status", 999)
                .then()
                .statusCode(404);
    }

    @Test
    void updateStatusWithoutToken() {
        int hostid = createAHost("firewall", "U8");
        int softwareid = createASoftware(hostid, "opnsense", "opnsense", "23.1");
        int findingid = createAFinding(softwareid, "CVE-2024-0001", 9.8, "CRITICAL");

        //ingen token
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("status", "IN_PROGRESS"))
                .when()
                .put("/findings/{id}/status", findingid)
                .then()
                .statusCode(401);
    }

    //GET findings

    @Test
    void getFindingsDefaultSortIsCvssDescending() {
        int hostId = createAHost("firewall", "U8");
        int softwareId = createASoftware(hostId, "opnsense", "opnsense", "23.1");
        createAFinding(softwareId, "CVE-2024-0001", 3.1, "LOW");
        createAFinding(softwareId, "CVE-2024-0002", 9.8, "CRITICAL");
        createAFinding(softwareId, "CVE-2024-0003", 5.0, "MEDIUM");

        //ingen params, default er cvssScore desc
        given()
                .header("Authorization", "Bearer " + token)
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("cvssScore", contains(9.8f, 5.0f, 3.1f));
    }

    @Test
    void getFindingsSortedByCvss() {
        int hostId = createAHost("firewall", "U8");
        int softwareId = createASoftware(hostId, "opnsense", "opnsense", "23.1");
        createAFinding(softwareId, "CVE-2024-0001", 5.0, "MEDIUM");
        createAFinding(softwareId, "CVE-2024-0002", 9.8, "CRITICAL");
        createAFinding(softwareId, "CVE-2024-0003", 3.1, "LOW");

        //asc, lowest first
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("sort", "cvssScore")
                .queryParam("order", "asc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("cvssScore", contains(3.1f, 5.0f, 9.8f));

        //desc, highest first
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("sort", "cvssScore")
                .queryParam("order", "desc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("cvssScore", contains(9.8f, 5.0f, 3.1f));
    }

    @Test
    void getFindingsSortedBySoftwareName() {
        int hostId = createAHost("firewall", "U8");
        int nginx = createASoftware(hostId, "nginx", "f5", "1.24");
        int apache = createASoftware(hostId, "apache", "apache", "2.4");
        int opnsense = createASoftware(hostId, "opnsense", "opnsense", "23.1");
        createAFinding(nginx, "CVE-2024-0001", 3.1, "LOW");
        createAFinding(apache, "CVE-2024-0002", 9.8, "CRITICAL");
        createAFinding(opnsense, "CVE-2024-0003", 5.0, "MEDIUM");

        //asc, a-z
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("sort", "softwareName")
                .queryParam("order", "asc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("softwareName", contains("apache", "nginx", "opnsense"));

        //desc, z-a
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("sort", "softwareName")
                .queryParam("order", "desc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("softwareName", contains("opnsense", "nginx", "apache"));
    }

    @Test
    void getFindingsSortedByDetectedAt() {
        int hostId = createAHost("firewall", "U8");
        int softwareId = createASoftware(hostId, "opnsense", "opnsense", "23.1");

        createAFinding(softwareId, "CVE-2024-0001", 9.8, "CRITICAL");
        createAFinding(softwareId, "CVE-2024-0002", 3.1, "LOW");
        createAFinding(softwareId, "CVE-2024-0003", 5.1, "MEDIUM");

        //asc, oldest first
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("sort", "detectedAt")
                .queryParam("order", "asc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("cveId", contains("CVE-2024-0001", "CVE-2024-0002", "CVE-2024-0003"));

        //desc, newest first
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("sort", "detectedAt")
                .queryParam("order", "desc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("cveId", contains("CVE-2024-0003", "CVE-2024-0002", "CVE-2024-0001"));
    }

    @Test
    void getFindingsByStatusReturnsOnlyMatching() {
        int hostid = createAHost("firewall", "U8");
        int softwareid = createASoftware(hostid, "opnsense", "opnsense", "23.1");
        int finding1 = createAFinding(softwareid, "CVE-2024-0001", 3.1, "LOW");
        int finding2 = createAFinding(softwareid, "CVE-2024-0002", 9.8, "CRITICAL");
        int finding3 = createAFinding(softwareid, "CVE-2024-0003", 5.0, "MEDIUM");
        int finding4 = createAFinding(softwareid, "CVE-2024-0004", 7.5, "HIGH");
        int finding5 = createAFinding(softwareid, "CVE-2024-0005", 2.0, "LOW");

        setStatus(finding1, "RESOLVED");
        setStatus(finding2, "IN_PROGRESS");
        setStatus(finding3, "IN_PROGRESS");
        //finding4 og finding5 er stadig OPEN

        //kun OPEN skal med
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("status", "OPEN")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("size()", is(2))
                .body("status", everyItem(equalTo("OPEN")))
                .body("cveId", containsInAnyOrder("CVE-2024-0004", "CVE-2024-0005"));

        //kun IN_PROGRESS skal med
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("status", "IN_PROGRESS")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("size()", is(2))
                .body("status", everyItem(equalTo("IN_PROGRESS")))
                .body("cveId", containsInAnyOrder("CVE-2024-0002", "CVE-2024-0003"));
    }

    @Test
    void getFindingsFilteredByStatusAndSorted() {
        int hostId = createAHost("firewall", "U8");
        int softwareId = createASoftware(hostId, "opnsense", "opnsense", "23.1");
        createAFinding(softwareId, "CVE-2024-0001", 9.8, "CRITICAL");
        int resolved = createAFinding(softwareId, "CVE-2024-0002", 7.5, "HIGH");
        createAFinding(softwareId, "CVE-2024-0003", 3.1, "LOW");
        createAFinding(softwareId, "CVE-2024-0004", 5.0, "MEDIUM");

        setStatus(resolved, "RESOLVED");

        //kun OPEN, lowest first, resolved skal ikke med
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("status", "OPEN")
                .queryParam("sort", "cvssScore")
                .queryParam("order", "asc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("cveId", contains("CVE-2024-0003", "CVE-2024-0004", "CVE-2024-0001"));
    }

    @Test
    void getFindingsByHostReturnsOnlyThatHost() {
        int host1 = createAHost("firewall", "U8");
        int host2 = createAHost("webserver", "VM");

        int software1 = createASoftware(host1, "opnsense", "opnsense", "23.1");
        int software2 = createASoftware(host1, "nginx", "f5", "1.24");
        int software3 = createASoftware(host2, "apache", "apache", "2.4");

        createAFinding(software1, "CVE-2024-0001", 3.1, "LOW");
        createAFinding(software1, "CVE-2024-0002", 6.5, "MEDIUM");
        createAFinding(software2, "CVE-2024-0003", 9.8, "CRITICAL");
        createAFinding(software3, "CVE-2023-0004", 5.0, "MEDIUM");
        createAFinding(software3, "CVE-2023-0005", 7.5, "HIGH");

        //kun findings fra host1
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("hostId", host1)
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("size()", is(3))
                .body("hostName", everyItem(equalTo("firewall")))
                .body("cveId", containsInAnyOrder("CVE-2024-0001", "CVE-2024-0002", "CVE-2024-0003"));

        //kun findings fra host2
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("hostId", host2)
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("size()", is(2))
                .body("hostName", everyItem(equalTo("webserver")))
                .body("cveId", containsInAnyOrder("CVE-2023-0004", "CVE-2023-0005"));
    }

    @Test
    void getFindingsByHostFilteredByStatusAndSorted() {
        int host1 = createAHost("firewall", "U8");
        int host2 = createAHost("webserver", "VM");
        int software1 = createASoftware(host1, "opnsense", "opnsense", "23.1");
        int software2 = createASoftware(host2, "apache", "apache", "2.4");

        createAFinding(software1, "CVE-2024-0001", 5.0, "MEDIUM");
        createAFinding(software1, "CVE-2024-0002", 9.8, "CRITICAL");
        createAFinding(software1, "CVE-2024-0003", 1.5, "LOW");
        int resolved = createAFinding(software1, "CVE-2024-0004", 3.1, "LOW");
        createAFinding(software2, "CVE-2024-0005", 7.0, "HIGH");

        setStatus(resolved, "RESOLVED");

        //kun host1, kun OPEN, highest first
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("hostId", host1)
                .queryParam("status", "OPEN")
                .queryParam("sort", "cvssScore")
                .queryParam("order", "desc")
                .when()
                .get("/findings")
                .then()
                .statusCode(200)
                .body("cveId", contains("CVE-2024-0002", "CVE-2024-0001", "CVE-2024-0003"));
    }

    @Test
    void getFindingsByHostThatDoesNotExistReturns404() {
        //host findes ikke
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("hostId", 9999)
                .when()
                .get("/findings")
                .then()
                .statusCode(404);
    }

    @Test
    void getFindingsWithInvalidParametersReturns400() {
        //invalid sort
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("sort", "xxx")
                .when()
                .get("/findings")
                .then()
                .statusCode(400);

        //invalid order
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("order", "up")
                .when()
                .get("/findings")
                .then()
                .statusCode(400);

        //invalid status
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("status", "xxx")
                .when()
                .get("/findings")
                .then()
                .statusCode(400);

        //hostId er ikke et tal
        given()
                .header("Authorization", "Bearer " + token)
                .queryParam("hostId", "abc")
                .when()
                .get("/findings")
                .then()
                .statusCode(400);
    }

    @Test
    void getFindingsWithoutTokenReturns401() {
        //ingen token
        given()
                .when()
                .get("/findings")
                .then()
                .statusCode(401);
    }

}