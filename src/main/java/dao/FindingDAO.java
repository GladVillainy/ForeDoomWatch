package dao;

import entities.Finding;
import entities.FindingStatus;
import exceptions.DatabaseException;
import exceptions.ValidationException;
import io.javalin.http.HttpStatus;
import jakarta.persistence.*;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.processing.Find;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Data access object (DAO) for the entities of type {@link Finding}.
 * FindingDAO extends {@link GenericDAO}, therefore inherits the same CRUD (Create, Read, Update, Delete)
 * methods from {@link GenericDAO}.
 * The DAO contains custom methods for reading a user's findings, optionally filtered by status or host
 * and sorted by CVSS score, detection date or software name: {@link #readFindings(Long, Long, Long, FindingStatus, String, String)},
 * and {@link #doesItExist(Long, String)} to check for duplicates.
 */
public class FindingDAO extends GenericDAO<Finding, Long> {
    public FindingDAO(EntityManagerFactory emf) {
        super(emf, Finding.class);
    }

    /**
     * Check whether a finding already exists
     *
     * @param softwareId id of the software
     * @param vulnerabilityId the cve id from vulnerability
     * @return true if a finding for this software and vulnerability already exists, otherwise false
     * @throws ValidationException if softwareId or vulnerabilityId is null (status code 400)
     * @throws DatabaseException   if the database query fails (status code 500)
     */
    public boolean doesItExist(Long softwareId, String vulnerabilityId) {
        ValidationException.requireValue(softwareId, "id", "software");
        ValidationException.requireValue(vulnerabilityId, "id", "vulnerability");

        try (EntityManager entityManager = emf.createEntityManager()) {
            String jpql = "SELECT count(f) from Finding  f where f.software.softwareId = " +
                    ":softwareId and f.vulnerability.vulnerabilityId = :vulnerabilityId";

            try {
                TypedQuery<Long> query = entityManager.createQuery(jpql, Long.class);
                query.setParameter("softwareId", softwareId);
                query.setParameter("vulnerabilityId", vulnerabilityId);

                return query.getSingleResult() > 0;
            } catch (Exception e) {
                throw new DatabaseException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Fetching data failed with error message: " + e);
            }
        }

    }

    /**
     * readFindings is a read method that returns findings sorted by the user's request through the endpoint.
     * @param userId to verify the user owns the data and to find the right data for that user.
     * @param hostId optional, if null it finds all findings across hosts.
     * @param status optional, if null it finds all the findings, if not it finds the selected status
     * @param sort the field to sort by, one of cvssScore, detectedAt or softwareName
     * @param order sorts either asc or desc, alphabetical or numeric
     * @return a list of findings sorted by the given field and order, empty if none match
     * @throws DatabaseException if the database query fails (status code 500)
     */
    public List<Finding> readFindings(Long userId, Long hostId, Long softwareId, FindingStatus status, String sort, String order) {
        try (EntityManager entityManager = emf.createEntityManager()) {
            String jpql = "SELECT f FROM Finding f WHERE f.software.host.user.userId = :userId";

            if (status != null) {
                jpql += " AND f.status = :status";
            }

            if(softwareId != null){
                jpql += " AND f.software.softwareId = :softwareId";
            }

            if(hostId != null){
                jpql += " AND f.software.host.hostId = :hostId";
            }

            // sort og order er tjekket i controlleren, og udtrykket kommer fra SORT_FIELDS
            jpql += " ORDER BY " + SORT_FIELDS.get(sort) + " " + order.toUpperCase() + " NULLS LAST";

            try {
                TypedQuery<Finding> query = entityManager.createQuery(jpql, Finding.class);
                query.setParameter("userId", userId);
                if (status != null) {
                    query.setParameter("status", status);
                }

                if(softwareId != null){
                    query.setParameter("softwareId", softwareId);
                }

                if(hostId != null){
                    query.setParameter("hostId", hostId);
                }
                return query.getResultList();
            } catch (PersistenceException e) {
                throw new DatabaseException("Getting findings failed: ", e);
            }
        }
    }

    /**
     * Deletes all findings that belong to the given software.
     * @param softwareId the given softwares id
     * @param userId the users id (for check)
     * @return an int of the amount of rows deleted
     * @throws DatabaseException if something internal went wrong
     * and rolls back if the connection is still open
     */
    public int deleteBySoftware(Long softwareId, Long userId) {
        try (EntityManager entityManager = emf.createEntityManager()) {
            entityManager.getTransaction().begin();
            try {
                String jpql = "DELETE FROM Finding f WHERE f.software.softwareId = :softwareId AND f.software.host.user.userId = :userId";
                Query query = entityManager.createQuery(jpql);
                query.setParameter("softwareId", softwareId);
                query.setParameter("userId", userId);
                int deleted = query.executeUpdate();
                entityManager.getTransaction().commit();

                return deleted;
            } catch (PersistenceException e) {
                if (entityManager.getTransaction().isActive()) {
                    entityManager.getTransaction().rollback();
                }
                throw new DatabaseException("Deleting findings for software failed: ", e);
            }
        }
    }


    /**
     * Translates the sort names accepted by the endpoint to the matching JPQL field.
     * Only values from this map are added to the query, so user input is never
     * inserted directly into the JPQL.
     */
    private static final Map<String, String> SORT_FIELDS = Map.of(
            "cvssScore",    "f.vulnerability.metrics.cvssScore",
            "detectedAt",   "f.detectedAt",
            "softwareName", "f.software.softwareName"
    );
}
