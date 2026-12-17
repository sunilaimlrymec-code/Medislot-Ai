package com.medislot.patient;

import com.medislot.patient.entity.Patient;
import com.medislot.patient.entity.UserAccount;
import com.medislot.patient.repository.PatientRepository;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class AdminPatientQueriesTests {
    @Test
    void hibernateCompilesDirectoryQueriesAgainstTheExistingEntityMappingsWithoutJdbc() {
        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .build();
        try {
            var metadata = new MetadataSources(registry).addAnnotatedClass(Patient.class)
                    .addAnnotatedClass(UserAccount.class).buildMetadata();
            try (var factory = metadata.buildSessionFactory(); var session = factory.openSession()) {
                assertDoesNotThrow(() -> {
                    var directory = PatientRepository.class.getMethod("findDirectory", String.class, Boolean.class, Pageable.class);
                    session.createSelectionQuery(directory.getAnnotation(Query.class).value(), Patient.class)
                            .setParameter("search", "").setParameter("active", null);
                    for (String method : new String[] {"findDirectoryPatient", "lockDirectoryPatient"}) {
                        session.createSelectionQuery(PatientRepository.class.getMethod(method, String.class)
                                .getAnnotation(Query.class).value(), Patient.class);
                    }
                });
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}
