package reliefmesh.engine.record

/*
 * Random histories for each record type: how a record is created, and the
 * edits phones may make to it. Shared by the law, codec and version tests.
 */

private val home = Location.ofDegrees(14.5995, 120.9842)
private val shelter = Location.ofDegrees(14.6091, 121.0223)

val rescueEdits: List<Edit<RescueRequest>> = listOf(
    Edit("status=IN_PROGRESS") { r, c -> r.copy(status = r.status.set(RescueStatus.IN_PROGRESS, c)) },
    Edit("status=RESOLVED") { r, c -> r.copy(status = r.status.set(RescueStatus.RESOLVED, c)) },
    Edit("people=5") { r, c -> r.copy(peopleCount = r.peopleCount.set(5, c)) },
    Edit("people=2") { r, c -> r.copy(peopleCount = r.peopleCount.set(2, c)) },
    Edit("note=roof") { r, c -> r.copy(note = r.note.set("on the roof", c)) },
    Edit("location=shelter") { r, c -> r.copy(location = r.location.set(shelter, c)) },
    Edit("+insulin") { r, c -> r.copy(needs = r.needs.add("insulin", c)) },
    Edit("-insulin") { r, c -> r.copy(needs = r.needs.remove("insulin", c)) },
    Edit("+water") { r, c -> r.copy(needs = r.needs.add("water", c)) },
    Edit("-water") { r, c -> r.copy(needs = r.needs.remove("water", c)) },
)

val rescueRequests = phoneHistories(
    create = { clock -> RescueRequest.create(clock, home, peopleCount = 3, needs = listOf("water")) },
    edits = rescueEdits,
    merge = RescueRequest::merge,
)

val personEdits: List<Edit<MissingPerson>> = listOf(
    Edit("status=FOUND_SAFE") { p, c -> p.copy(status = p.status.set(PersonStatus.FOUND_SAFE, c)) },
    Edit("status=FOUND_INJURED") { p, c -> p.copy(status = p.status.set(PersonStatus.FOUND_INJURED, c)) },
    Edit("age=35") { p, c -> p.copy(age = p.age.set(35, c)) },
    Edit("name=Maria L.") { p, c -> p.copy(name = p.name.set("Maria L.", c)) },
    Edit("description=red jacket") { p, c -> p.copy(description = p.description.set("red jacket", c)) },
    Edit("lastSeen=shelter") { p, c -> p.copy(lastSeen = p.lastSeen.set(shelter, c)) },
)

val missingPersons = phoneHistories(
    create = { clock -> MissingPerson.create(clock, "Maria Lopez", home, age = 34) },
    edits = personEdits,
    merge = MissingPerson::merge,
)

val resourceEdits: List<Edit<ResourcePoint>> = listOf(
    Edit("closed") { r, c -> r.copy(open = r.open.set(false, c)) },
    Edit("open") { r, c -> r.copy(open = r.open.set(true, c)) },
    Edit("kind=SHELTER") { r, c -> r.copy(kind = r.kind.set(ResourceKind.SHELTER, c)) },
    Edit("name=Gym B") { r, c -> r.copy(name = r.name.set("Gym B", c)) },
    Edit("location=home") { r, c -> r.copy(location = r.location.set(home, c)) },
    Edit("+blankets") { r, c -> r.copy(supplies = r.supplies.add("blankets", c)) },
    Edit("-blankets") { r, c -> r.copy(supplies = r.supplies.remove("blankets", c)) },
    Edit("-water") { r, c -> r.copy(supplies = r.supplies.remove("water", c)) },
    Edit("+water") { r, c -> r.copy(supplies = r.supplies.add("water", c)) },
)

val resourcePoints = phoneHistories(
    create = { clock -> ResourcePoint.create(clock, ResourceKind.WATER, "School gym", shelter, listOf("water")) },
    edits = resourceEdits,
    merge = ResourcePoint::merge,
)
