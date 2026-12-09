package com.shiyuan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.shiyuan.dao.entity.db.Event;

class EventTypesTest {

    @Test
    void defaults_are_1_3_0() {
        assertThat(EventTypes.defaultMultiple(EventTypes.REGULAR)).isEqualTo(1);
        assertThat(EventTypes.defaultMultiple(EventTypes.PLAYOFF)).isEqualTo(3);
        assertThat(EventTypes.defaultMultiple(EventTypes.PRACTICE)).isZero();
    }

    @Test
    void practiceWithMultipleOne_rejected() {
        assertThatThrownBy(() -> EventTypes.validate(EventTypes.PRACTICE, 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("PRACTICE");
    }

    @Test
    void unknownType_rejected() {
        assertThatThrownBy(() -> EventTypes.validate("FINAL", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("FINAL");
    }

    @Test
    void negativeMultiple_rejected() {
        assertThatThrownBy(() -> EventTypes.validate(EventTypes.REGULAR, -1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("multiple");
    }

    @Test
    void validCombinations_accepted() {
        EventTypes.validate(EventTypes.REGULAR, 2);
        EventTypes.validate(EventTypes.PLAYOFF, 4);
        EventTypes.validate(EventTypes.PRACTICE, 0);
        EventTypes.validate(EventTypes.REGULAR, 0);
    }

    @Test
    void normalise_nullTypeBecomesRegularTimesOne() {
        Event e = new Event();
        e.setEventType(null);
        e.setPointMultiple(null);
        EventTypes.normalise(e);
        assertThat(e.getEventType()).isEqualTo("REGULAR");
        assertThat(e.getPointMultiple()).isEqualTo(1);
    }

    @Test
    void normalise_playoffWithoutMultipleGetsThree() {
        Event e = new Event();
        e.setEventType("playoff");
        e.setPointMultiple(null);
        EventTypes.normalise(e);
        assertThat(e.getEventType()).isEqualTo("PLAYOFF");
        assertThat(e.getPointMultiple()).isEqualTo(3);
    }

    @Test
    void newEvent_defaultsToRegularTimesOne() {
        Event e = new Event();
        assertThat(e.getEventType()).isEqualTo("REGULAR");
        assertThat(e.getPointMultiple()).isEqualTo(1);
    }
}
