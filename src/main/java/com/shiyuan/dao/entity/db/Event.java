package com.shiyuan.dao.entity.db;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

@Entity
@Table(name = "Event")
public class Event {
	
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "event_name")
	private String eventName;
	
	@Column(name = "event_desc")
	private String eventDesc;	
	
	@Column(name = "event_date")
	private LocalDate eventDate;
	
	@Column(name = "event_story")
	private String eventStory;
	
	@Column(name = "status")
	private String status;

	/** REGULAR, PLAYOFF or PRACTICE (see EventTypes). Defaults keep events created without it valid. */
	@Column(name = "event_type", nullable = false)
	private String eventType = "REGULAR";

	/** PGC Cup points multiplier: event points = (16 - rank) x this. */
	@Column(name = "point_multiple", nullable = false)
	private Integer pointMultiple = 1;
	
	@ManyToOne
	@JoinColumn(name="course")
	private Course course;
	
	@ManyToOne
	@JoinColumn(name="season", nullable=false)
	private Season season;
	
	@ManyToOne
	@JoinColumn(name="host_player")
	private Player player;

	@ManyToOne
	@JoinColumn(name = "tournament_id")
	@JsonIgnore
	private Tournament tournament;
	
	@OneToMany(mappedBy="event", cascade=CascadeType.ALL, orphanRemoval=true, fetch=FetchType.EAGER)
	private List<Tee> teeList;

	public String getEventType() {
		return eventType;
	}
	public void setEventType(String eventType) {
		this.eventType = eventType;
	}
	public Integer getPointMultiple() {
		return pointMultiple;
	}
	public void setPointMultiple(Integer pointMultiple) {
		this.pointMultiple = pointMultiple;
	}
	public Long getId() {
		return id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public String getEventName() {
		return eventName;
	}

	public void setEventName(String eventName) {
		this.eventName = eventName;
	}

	public String getEventDesc() {
		return eventDesc;
	}

	public void setEventDesc(String eventDesc) {
		this.eventDesc = eventDesc;
	}



	public String getEventStory() {
		return eventStory;
	}

	public void setEventStory(String eventStory) {
		this.eventStory = eventStory;
	}

	public Course getCourse() {
		return course;
	}

	public void setCourse(Course course) {
		this.course = course;
	}

	public Season getSeason() {
		return season;
	}

	public void setSeason(Season season) {
		this.season = season;
	}

	public Player getPlayer() {
		return player;
	}

	public void setPlayer(Player player) {
		this.player = player;
	}

	public List<Tee> getTeeList() {
		return teeList;
	}

	public void setTeeList(List<Tee> teeList) {
		this.teeList = teeList;
	}

	public LocalDate getEventDate() {
		return eventDate;
	}

	public void setEventDate(LocalDate eventDate) {
		this.eventDate = eventDate;
	}

	@Override
	public String toString() {
		return "Event [id=" + id + ", eventName=" + eventName + ", eventDesc=" + eventDesc + ", eventDate=" + eventDate
				+ ", eventStory=" + eventStory + ", status=" + status + ", course=" + course + ", season=" + season
				+ ", player=" + player + ", teeList=" + teeList + "]";
	}

	public String getStatus() {
		return status;
	}

	public void setStatus(String status) {
		this.status = status;
	}

	public Tournament getTournament() { return tournament; }
	public void setTournament(Tournament tournament) { this.tournament = tournament; }

	public Long getTournamentId() { return tournament != null ? tournament.getId() : null; }
	public String getTournamentName() { return tournament != null ? tournament.getName() : null; }


	
	
	
	
	
	
	
	

}
