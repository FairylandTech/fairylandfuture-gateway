package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.application.testkit.Rows.AcmeAccountRow;
import com.fairylandfuture.gateway.domain.model.certificate.AcmeAccountDomain;
import com.fairylandfuture.gateway.domain.repository.AcmeAccountRepository;

import java.util.Optional;

final class MemoryAcmeAccountRepository implements AcmeAccountRepository {

    private final MemoryDatabase database;

    MemoryAcmeAccountRepository(MemoryDatabase database) {
        this.database = database;
    }

    @Override
    public Optional<AcmeAccountDomain> find(String directory) {
        return database.acmeAccounts.find(row -> row.directory.equals(directory))
                .map(row -> AcmeAccountDomain.builder().id(row.id).directory(row.directory)
                        .accountUrl(row.accountUrl).privateKey(row.privateKey).enabled(row.enabled)
                        .createdAt(row.createdAt).updatedAt(row.updatedAt).build());
    }

    @Override
    public void add(AcmeAccountDomain account) {
        AcmeAccountRow row = new AcmeAccountRow();
        row.directory = account.getDirectory();
        row.accountUrl = account.getAccountUrl();
        row.privateKey = account.getPrivateKey();
        database.acmeAccounts.insert(row);
    }

    @Override
    public void remove(String directory) {
        database.acmeAccounts.delete(row -> row.directory.equals(directory));
    }
}
