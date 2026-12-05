package com.ecofood.app.proposition.repository;

import com.ecofood.app.proposition.entity.PropositionEntity;
import java.util.List;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface PropositionRepository extends MongoRepository<PropositionEntity, ObjectId> {
    List<PropositionEntity> findByEnterpriseIdAndDeletedFalse(ObjectId enterprise);

    /** Enterprise directory listing, widened to include owned REGIONAL_ENTERPRISE children — see PropositionAccess.Actor.enterpriseReadScope. */
    List<PropositionEntity> findByEnterpriseIdInAndDeletedFalse(List<ObjectId> enterprises);

    List<PropositionEntity> findByDeletedFalse();

    /** Every Proposition that has this Product in its product list — callers must still filter plans[] by the matching productId themselves, since a Proposition can mix Plans from several Products. */
    List<PropositionEntity> findByProductIdsContainingAndDeletedFalse(ObjectId productId);

    List<PropositionEntity>
            findByDefinitionDistributionPartnerIdsInOrDefinitionBrandIdInOrPlansTenantIdsIn(
                    List<String> partners, List<String> brands, List<String> tenants);

    List<PropositionEntity> findByDefinitionDistributionPartnerIdsInAndDeletedFalse(
            List<String> partners);
}
