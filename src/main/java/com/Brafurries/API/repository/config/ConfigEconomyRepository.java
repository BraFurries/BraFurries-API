package com.Brafurries.API.repository.config;

import com.Brafurries.API.entity.config.ConfigEconomy;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ConfigEconomyRepository extends JpaRepository<ConfigEconomy, Integer> {
    @Query("select c.currencyPrefix from ConfigEconomy c where c.communityDiscord.guildId = :guildId")
    Optional<String> findCurrencyPrefixByGuildId(@Param("guildId") Long guildId);
}
