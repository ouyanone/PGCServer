package com.shiyuan.dao.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.shiyuan.dao.entity.db.SeasonPoints;

public interface SeasonPointsRepository extends JpaRepository<SeasonPoints, SeasonPoints.Key> {

    List<SeasonPoints> findBySeasonIdOrderByRankNoAsc(Long seasonId);

    boolean existsBySeasonId(Long seasonId);

    @Modifying
    @Query("DELETE FROM SeasonPoints sp WHERE sp.seasonId = :seasonId")
    void deleteBySeasonId(@Param("seasonId") Long seasonId);
}
