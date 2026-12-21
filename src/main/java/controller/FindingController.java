package controller;

import dao.FindingDAO;
import dao.HostDAO;
import dao.SoftwareDAO;
import dto.FindingDetailDTO;
import dto.FindingDTO;
import entities.Finding;
import entities.FindingStatus;
import entities.Host;
import entities.Software;
import exceptions.ApiException;
import exceptions.DatabaseException;
import exceptions.ValidationException;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import mapper.FindingMapper;
import security.dao.UserDAO;
import security.entities.User;
import utils.AuthUtil;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

public class FindingController {
    private FindingMapper findingMapper;
    private FindingDAO findingDAO;
    private UserDAO userDAO;
    private HostDAO hostDAO;
    private SoftwareDAO softwareDAO;

    public FindingController(FindingMapper findingMapper,SoftwareDAO softwareDAO, HostDAO hostDAO, FindingDAO findingDAO, UserDAO userDAO) {
        this.findingMapper = findingMapper;
        this.findingDAO = findingDAO;
        this.userDAO = userDAO;
        this.hostDAO = hostDAO;
        this.softwareDAO = softwareDAO;

    }

    public void getById(Context ctx){
        Long findingId = getLongId(ctx);
        ValidationException.requireValue(findingId, "id", "Finding");
        User user = AuthUtil.getLoggedInUser(ctx, userDAO);

        try {
            Finding finding = findingDAO.read(findingId);
            if (finding == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Finding could not be found");
            }
            FindingDetailDTO findingDetailDTO = findingMapper.toDetailDTO(finding);

            ValidationException.validateOwnership(finding.getSoftware(), user);
            ValidationException.validateOwnership(finding.getSoftware().getHost(), user);

            ctx.status(HttpStatus.OK);
            ctx.json(findingDetailDTO);

        } catch (DatabaseException e){
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    public void updateStatus(Context ctx) {
        //få info
        Long findingId = getLongId(ctx);
        ValidationException.requireValue(findingId, "id", "Finding");
        try {
            Finding finding = findingDAO.read(findingId);
            if (finding == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Finding could not be found");
            }

            ValidationException.validateOwnership(finding.getSoftware(), AuthUtil.getLoggedInUser(ctx, userDAO));
            FindingDTO findingDTO = ctx.bodyAsClass(FindingDTO.class);


            ValidationException.requireValue(findingDTO.status(), "status", "Finding");

            finding.setStatus(findingDTO.status());
            finding.setUpdatedAt(LocalDateTime.now());

            if (findingDTO.status() == FindingStatus.RESOLVED) {
                finding.setResolvedAt(LocalDateTime.now());
            } else {
                finding.setResolvedAt(null);
            }

            Finding updatedFinding = findingDAO.update(finding);
            FindingDTO findingDTOUpdated = findingMapper.toDTO(updatedFinding);

            ctx.status(HttpStatus.OK);
            ctx.json(findingDTOUpdated);

        } catch (DatabaseException e){
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    public void getAll(Context ctx) {
        //verficy
        User user = AuthUtil.getLoggedInUser(ctx, userDAO);
        Long userId = user.getID();
        ValidationException.requireValue(userId, "id", "User");

        //hent param
        String statusText = ctx.queryParam("status");
        String sort = ctx.queryParam("sort");
        String order = ctx.queryParam("order");
        String hostIdText = ctx.queryParam("hostId");
        String softwareIdText = ctx.queryParam("softwareId");


        //Status er valgfrit, tjek om null hvis ikke videre
        FindingStatus status = null;
        if (statusText != null) {
            try {
                //ToUppercase til match
                status = FindingStatus.valueOf(statusText.toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST,
                        "Finding status must be one of: OPEN, IN_PROGRESS, RESOLVED");
            }
        }

        Long hostId = null;
        if(hostIdText != null){
            try {
                hostId = Long.parseLong(hostIdText);
            } catch (NumberFormatException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Something went wrong with the host id, please try again:" + e);
            }
            Host host = hostDAO.read(hostId);
            if (host == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Host could not be found");
            }
            ValidationException.validateOwnership(host, user);
        }

        Long softwareId = null;
        if(softwareIdText != null){
            try {
                softwareId = Long.parseLong(softwareIdText);
            } catch (NumberFormatException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Something went wrong with the software id, please try again:" + e);
            }
            Software software = softwareDAO.read(softwareId);
            ValidationException.validateOwnership(software, user);
        }

        //default sort options
        if (sort == null) {
            sort = "cvssScore";
        }

        if (order == null) {
            order = "desc";
        }

        //verify value mod options
        if (!SORT_OPTIONS.contains(sort)) {
            throw new ValidationException(HttpStatus.BAD_REQUEST,
                    "Sort must be one of: cvssScore, detectedAt, softwareName");
        }

        //lower case to better match
        order = order.toLowerCase();
        if (!order.equals("asc") && !order.equals("desc")) {
            throw new ValidationException(HttpStatus.BAD_REQUEST, "Order must be asc or desc");
        }

        //DAO
        try {
            List<Finding> findings = findingDAO.readFindings(userId, hostId, softwareId, status, sort, order);
            List<FindingDetailDTO> findingDTOS = findingMapper.toDetailDTOList(findings);

            ctx.status(HttpStatus.OK);
            ctx.json(findingDTOS);
        } catch (DatabaseException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    private static final Set<String> SORT_OPTIONS = Set.of("cvssScore", "detectedAt", "softwareName");

    private Long getLongId(Context ctx) {
        return ctx.pathParamAsClass("id", Long.class).get();
    }
}