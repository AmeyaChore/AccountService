package com.ameya.accountservice.repository;

import com.ameya.accountservice.model.AccountEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountRepository extends JpaRepository<AccountEntity, String> {
}