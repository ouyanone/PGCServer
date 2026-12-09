package com.shiyuan.dao.repository;

import java.util.List;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import com.shiyuan.dao.entity.db.Player;

public interface PlayerRepository extends CrudRepository<Player, Long>{

	
	Player findFirstByGhinNumber(String id);
	
	Iterable<Player> findByIsActive(boolean isActive);

	Player findByNickName(String trim);

	List<Player> findByIsActiveTrueOrderByPgcPointsDesc();

	/** The club assistant's "me": the login email, matched case-insensitively. */
	List<Player> findByEmailIgnoreCase(String email);

	/** New PGC Cup season: every player, active or not, starts at 0. */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("UPDATE Player p SET p.pgcPoints = 0")
	int zeroAllPgcPoints();

	// Flush pending changes first and clear afterwards, so a Player loaded earlier in the same transaction
	// can never be saved later with its stale pgc_points (review finding, 2026-12-09).
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("UPDATE Player p SET p.pgcPoints = :points WHERE p.id = :id")
	void updatePgcPoints(@Param("id") Long id, @Param("points") int points);
	

}
