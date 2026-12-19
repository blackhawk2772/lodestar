# Lodestar

A compass-based location sharing system that points people toward friends and trackers during outdoor activities.

## Language

**Excursion**:
An active, time-bounded shared outing (such as a bike ride or hike) joined via a short-lived invite code, during which **Participants** share their latest **Position** with one another.
_Avoid_: Session, Group, Room, Outing, Trip

**Participant**:
A person currently joined to an active **Excursion**, identified by an anonymous per-**Excursion** session token and chosen display name.
_Avoid_: User, Account, Attendee, Member

**Host**:
The **Participant** who created an **Excursion** and holds moderation controls (rotating the join code, ending the **Excursion** early, or extending its duration).
_Avoid_: Admin, Owner, Creator

**Target**:
Any trackable entity a **Participant** can point their compass toward inside an **Excursion** — currently another **Participant**, and extensible to hardware trackers (such as pet or gear trackers).
_Avoid_: Pin, Marker, Beacon

**Position**:
A **Target**'s latest known geospatial location (latitude, longitude, optional altitude, heading, and accuracy) and timestamp, held strictly in memory rather than as a historical trail.
_Avoid_: Fix, Ping, Breadcrumb, Trackpoint, Coordinate
