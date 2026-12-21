package controller;

import dao.FindingDAO;
import dao.HostDAO;
import dao.SoftwareDAO;
import dto.FindingDetailDTO;
import dto.SoftwareDTO;
import entities.Finding;
import entities.Host;
import entities.Software;
import exceptions.ApiException;
import exceptions.ValidationException;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import mapper.FindingMapper;
import mapper.SoftwareMapper;
import security.dao.UserDAO;
import security.entities.User;
import utils.AuthUtil;
import utils.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

public class SoftwareController implements IController {
    private SoftwareMapper softwareMapper;
    private SoftwareDAO softwareDAO;
    private UserDAO userDAO;
    private HostDAO hostDAO;
    private Service service;
    private FindingMapper findingMapper;
    private FindingDAO findingDAO;

    public SoftwareController(SoftwareMapper softwareMapper,FindingDAO findingDAO, SoftwareDAO softwareDAO, UserDAO userDAO,
                              HostDAO hostDAO, Service service, FindingMapper findingMapper) {
        this.softwareMapper = softwareMapper;
        this.softwareDAO = softwareDAO;
        this.userDAO = userDAO;
        this.hostDAO = hostDAO;
        this.service = service;
        this.findingMapper = findingMapper;
        this.findingDAO = findingDAO;
    }

    private static final Logger logger = LoggerFactory.getLogger(SoftwareController.class);

    @Override
    public void getAll(Context ctx) {
        User user = AuthUtil.getLoggedInUser(ctx, userDAO);

        List<Software> softwareList = softwareDAO.readByUser(user.getID());
        List<SoftwareDTO> softwareDTOList = softwareMapper.toDTOList(softwareList);

        ctx.status(HttpStatus.OK);
        ctx.json(softwareDTOList);
    }

    @Override
    public void getById(Context ctx) {
        long id = getLongId(ctx);
        Software software = softwareDAO.read(id);
        if (software == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Software could not be found");
        }
        ValidationException.validateOwnership(software, AuthUtil.getLoggedInUser(ctx, userDAO));

        SoftwareDTO softwareDTO = softwareMapper.toDTO(software);
        ctx.status(HttpStatus.OK);
        ctx.json(softwareDTO);
    }

    @Override
    public void create(Context ctx) {
        //validere og hent host
        long hostId = ctx.pathParamAsClass("hostId", Long.class).get();
        Host host = hostDAO.read(hostId);
        ValidationException.validateOwnership(host, AuthUtil.getLoggedInUser(ctx, userDAO));

        //byggelse af software
        SoftwareDTO softwareDTO = ctx.bodyAsClass(SoftwareDTO.class);
        ValidationException.requireValue(softwareDTO.softwareName(), "name", "software");
        ValidationException.requireValue(softwareDTO.vendor(), "vendor", "software");
        ValidationException.requireValue(softwareDTO.version(), "version", "software");

        Software software = softwareMapper.toEntity(softwareDTO);
        software.setHost(host);

        Software createdSoftware = softwareDAO.create(software);

        //scan
        try {
            service.findVulnerabilities(createdSoftware.getID());
        } catch (RuntimeException e){
            logger.warn("Scan failed for software " + createdSoftware.getID() + ", with msg: " + e.getMessage());
        }
        SoftwareDTO createdSoftwareDTO = softwareMapper.toDTO(createdSoftware);

        ctx.status(HttpStatus.CREATED);
        ctx.json(createdSoftwareDTO);
    }

    @Override
    public void update(Context ctx) {
        //get param
        long softwareId = getLongId(ctx);
        User user = AuthUtil.getLoggedInUser(ctx, userDAO);
        Long userId = user.getID();
        Software software = softwareDAO.read(softwareId);

        //verify user realtion to software
        ValidationException.validateOwnership(software, AuthUtil.getLoggedInUser(ctx, userDAO));

        SoftwareDTO softwareDTO = ctx.bodyAsClass(SoftwareDTO.class);

        //bliver true hvis navn, vendor eller version er ændret, for at indikere, at de findings så ikke passer længere
        boolean changed = false;

        if (softwareDTO.softwareName() != null && !softwareDTO.softwareName().equals(software.getSoftwareName())) {
            software.setSoftwareName(softwareDTO.softwareName());
            changed = true;
        }
        if (softwareDTO.version() != null && !softwareDTO.version().equals(software.getVersion())) {
            software.setVersion(softwareDTO.version());
            changed = true;
        }
        if (softwareDTO.vendor() != null && !softwareDTO.vendor().equals(software.getVendor())) {
            software.setVendor(softwareDTO.vendor());
            changed = true;
        }

        Software updatedSoftware = softwareDAO.update(software);

        //slet gamle findings.
        if (changed) {
            findingDAO.deleteBySoftware(softwareId, userId);
        }

        SoftwareDTO updatedSoftwareDTO = softwareMapper.toDTO(updatedSoftware);

        ctx.status(HttpStatus.OK);
        ctx.json(updatedSoftwareDTO);
    }

    @Override
    public void delete(Context ctx) {
        long id = getLongId(ctx);
        Software software = softwareDAO.read(id);
        if (software == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Software could not be found");
        }
        ValidationException.validateOwnership(software, AuthUtil.getLoggedInUser(ctx, userDAO));

        softwareDAO.delete(id);
        ctx.status(HttpStatus.OK);
        ctx.json(Map.of("message", "Software was deleted",
                "id", id));
    }

    public void scan(Context ctx) {
        // Hent id fra url og kald find findVulnerabilities
        long id = getLongId(ctx);
        Software software = softwareDAO.read(id);
        ValidationException.validateOwnership(software, AuthUtil.getLoggedInUser(ctx, userDAO));

        List<Finding> findings = service.findVulnerabilities(id);

        // Lav listen af Finding om til en liste af FindingDetailDTO
        List<FindingDetailDTO> findingDetailDTOList = findingMapper.toDetailDTOList(findings);

        // return json
        ctx.status(HttpStatus.OK);
        ctx.json(findingDetailDTOList);
    }

    public void getByHost(Context ctx) {
        // Hent hostId fra url
        long hostId = ctx.pathParamAsClass("hostId", Long.class).get();
        Host host = hostDAO.read(hostId);
        ValidationException.validateOwnership(host, AuthUtil.getLoggedInUser(ctx, userDAO));

        List<Software> softwares = softwareDAO.readByHost(hostId);
        List<SoftwareDTO> softwareDTOList = softwareMapper.toDTOList(softwares);

        ctx.status(HttpStatus.OK);
        ctx.json(softwareDTOList);
    }
}
