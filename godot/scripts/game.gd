# Godot 4.4+, GDScript; res://scripts/game.gd; mobile GL Compatibility. Procedural, asset-free 3D arena shooter.
extends Node3D

const ARENA_RADIUS: float = 18.0
const PLAYER_SPEED: float = 7.5
const FIRE_DELAY: float = 0.22
const MAX_ENEMIES: int = 8

var hp: int = 100
var energy: float = 100.0
var score: int = 0
var wave: int = 1
var kills_this_wave: int = 0
var fire_clock: float = 0.0
var spawn_clock: float = 0.0
var game_over: bool = false
var player: CharacterBody3D
var camera: Camera3D
var enemies: Array[Node3D] = []
var hud: Label
var status: Label
var touch_origin: Vector2 = Vector2.ZERO
var touch_vector: Vector2 = Vector2.ZERO
var firing: bool = false
var look_delta: Vector2 = Vector2.ZERO

func _ready() -> void:
	_build_world()
	_build_player()
	_build_hud()
	for i in range(4):
		_spawn_enemy()
	_update_hud()

func _build_world() -> void:
	var world := WorldEnvironment.new()
	var env := Environment.new()
	env.background_mode = Environment.BG_COLOR
	env.background_color = Color(0.008, 0.018, 0.04)
	env.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
	env.ambient_light_color = Color(0.25, 0.48, 0.72)
	env.ambient_light_energy = 0.7
	world.environment = env
	add_child(world)
	var sun := DirectionalLight3D.new()
	sun.rotation_degrees = Vector3(-48, -32, 0)
	sun.light_color = Color(0.25, 0.72, 1.0)
	sun.light_energy = 1.3
	add_child(sun)
	var floor_body := StaticBody3D.new()
	floor_body.name = "ArenaFloor"
	var floor_mesh := MeshInstance3D.new()
	var plane := PlaneMesh.new()
	plane.size = Vector2(ARENA_RADIUS * 2.0, ARENA_RADIUS * 2.0)
	floor_mesh.mesh = plane
	var floor_mat := StandardMaterial3D.new()
	floor_mat.albedo_color = Color(0.025, 0.055, 0.09)
	floor_mat.roughness = 0.82
	floor_mat.emission_enabled = true
	floor_mat.emission = Color(0.015, 0.12, 0.18)
	floor_mat.emission_energy_multiplier = 0.55
	floor_mesh.material_override = floor_mat
	floor_body.add_child(floor_mesh)
	var floor_shape := CollisionShape3D.new()
	var box := BoxShape3D.new()
	box.size = Vector3(ARENA_RADIUS * 2.0, 0.4, ARENA_RADIUS * 2.0)
	floor_shape.shape = box
	floor_shape.position.y = -0.2
	floor_body.add_child(floor_shape)
	add_child(floor_body)
	_add_arena_lines()
	for i in range(10):
		var angle := TAU * float(i) / 10.0
		var radius := 13.0 if i % 2 == 0 else 8.5
		_add_pillar(Vector3(cos(angle) * radius, 1.0, sin(angle) * radius), i % 2 == 0)

func _add_arena_lines() -> void:
	var mat := StandardMaterial3D.new()
	mat.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	mat.albedo_color = Color(0.0, 0.9, 1.0)
	mat.emission_enabled = true
	mat.emission = Color(0.0, 0.72, 1.0)
	mat.emission_energy_multiplier = 1.8
	for i in range(-3, 4):
		var line := MeshInstance3D.new()
		var mesh := BoxMesh.new()
		mesh.size = Vector3(0.035, 0.025, 34.0)
		line.mesh = mesh
		line.position = Vector3(float(i) * 3.0, 0.025, 0)
		line.material_override = mat
		add_child(line)
		var cross := MeshInstance3D.new()
		var cross_mesh := BoxMesh.new()
		cross_mesh.size = Vector3(34.0, 0.025, 0.035)
		cross.mesh = cross_mesh
		cross.position = Vector3(0, 0.027, float(i) * 3.0)
		cross.material_override = mat
		add_child(cross)

func _add_pillar(pos: Vector3, cyan: bool) -> void:
	var body := StaticBody3D.new()
	body.position = pos
	var mesh_node := MeshInstance3D.new()
	var mesh := BoxMesh.new()
	mesh.size = Vector3(1.15, 2.0, 1.15)
	mesh_node.mesh = mesh
	var mat := StandardMaterial3D.new()
	mat.albedo_color = Color(0.04, 0.17, 0.25) if cyan else Color(0.18, 0.05, 0.2)
	mat.emission_enabled = true
	mat.emission = Color(0.0, 0.58, 0.85) if cyan else Color(0.72, 0.05, 0.36)
	mat.emission_energy_multiplier = 1.0
	mesh_node.material_override = mat
	body.add_child(mesh_node)
	var collision := CollisionShape3D.new()
	var shape := BoxShape3D.new()
	shape.size = mesh.size
	collision.shape = shape
	body.add_child(collision)
	add_child(body)
	var glow := OmniLight3D.new()
	glow.position = Vector3(0, 1.1, 0)
	glow.light_color = mat.emission
	glow.light_energy = 0.65
	glow.omni_range = 4.0
	body.add_child(glow)

func _build_player() -> void:
	player = CharacterBody3D.new()
	player.name = "Pilot"
	player.position = Vector3(0, 0.95, 0)
	var capsule := CollisionShape3D.new()
	var shape := CapsuleShape3D.new()
	shape.radius = 0.38
	shape.height = 1.8
	capsule.shape = shape
	player.add_child(capsule)
	camera = Camera3D.new()
	camera.current = true
	camera.position = Vector3(0, 0.58, 0)
	camera.fov = 78.0
	player.add_child(camera)
	add_child(player)

func _build_hud() -> void:
	var layer := CanvasLayer.new()
	layer.layer = 5
	add_child(layer)
	var panel := ColorRect.new()
	panel.color = Color(0.015, 0.035, 0.07, 0.78)
	panel.position = Vector2(18, 16)
	panel.size = Vector2(380, 78)
	layer.add_child(panel)
	hud = Label.new()
	hud.position = Vector2(30, 22)
	hud.add_theme_font_size_override("font_size", 18)
	hud.add_theme_color_override("font_color", Color(0.35, 0.95, 1.0))
	panel.add_child(hud)
	status = Label.new()
	status.anchor_left = 0.5
	status.anchor_right = 0.5
	status.offset_left = -130
	status.offset_right = 130
	status.offset_top = 16
	status.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	status.add_theme_font_size_override("font_size", 22)
	status.add_theme_color_override("font_color", Color(0.65, 0.97, 1.0))
	layer.add_child(status)
	var cross := Label.new()
	cross.text = "+"
	cross.anchor_left = 0.5
	cross.anchor_top = 0.5
	cross.anchor_right = 0.5
	cross.anchor_bottom = 0.5
	cross.offset_left = -14
	cross.offset_top = -26
	cross.offset_right = 14
	cross.offset_bottom = 4
	cross.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	cross.add_theme_font_size_override("font_size", 36)
	cross.add_theme_color_override("font_color", Color(0.15, 0.95, 1.0))
	layer.add_child(cross)
	var fire_button := Button.new()
	fire_button.text = "FIRE"
	fire_button.anchor_left = 1.0
	fire_button.anchor_top = 1.0
	fire_button.anchor_right = 1.0
	fire_button.anchor_bottom = 1.0
	fire_button.offset_left = -148
	fire_button.offset_top = -150
	fire_button.offset_right = -24
	fire_button.offset_bottom = -26
	fire_button.add_theme_font_size_override("font_size", 25)
	fire_button.add_theme_color_override("font_color", Color(0.55, 1.0, 1.0))
	fire_button.button_down.connect(func() -> void: firing = true)
	fire_button.button_up.connect(func() -> void: firing = false)
	layer.add_child(fire_button)
	var move_label := Label.new()
	move_label.text = "MOVE  ◉"
	move_label.anchor_top = 1.0
	move_label.anchor_bottom = 1.0
	move_label.offset_left = 26
	move_label.offset_top = -72
	move_label.offset_right = 175
	move_label.offset_bottom = -30
	move_label.add_theme_font_size_override("font_size", 17)
	move_label.add_theme_color_override("font_color", Color(0.2, 0.8, 0.92, 0.75))
	layer.add_child(move_label)
	var restart := Button.new()
	restart.text = "REDEPLOY"
	restart.anchor_left = 1.0
	restart.offset_left = -146
	restart.offset_top = 22
	restart.offset_right = -22
	restart.offset_bottom = 65
	restart.pressed.connect(_restart)
	layer.add_child(restart)

func _unhandled_input(event: InputEvent) -> void:
	if game_over:
		return
	if event is InputEventMouseMotion and Input.is_mouse_button_pressed(MOUSE_BUTTON_RIGHT):
		_rotate_view(event.relative * 0.003)
	elif event is InputEventScreenDrag:
		if event.position.x > get_viewport().get_visible_rect().size.x * 0.45:
			_rotate_view(event.relative * 0.006)
		else:
			touch_vector = ((event.position - touch_origin) / 90.0).limit_length(1.0)
	elif event is InputEventScreenTouch:
		if event.pressed and event.position.x < get_viewport().get_visible_rect().size.x * 0.45:
			touch_origin = event.position
			touch_vector = Vector2.ZERO
		elif not event.pressed:
			touch_vector = Vector2.ZERO
	elif event is InputEventKey and event.pressed and event.keycode == KEY_SPACE:
		fire()

func _rotate_view(delta: Vector2) -> void:
	player.rotate_y(-delta.x)
	camera.rotate_x(-delta.y)
	camera.rotation.x = clampf(camera.rotation.x, deg_to_rad(-78), deg_to_rad(78))

func _physics_process(delta: float) -> void:
	if game_over:
		return
	fire_clock = maxf(0.0, fire_clock - delta)
	energy = minf(100.0, energy + delta * 11.0)
	var input := Vector2.ZERO
	input.x = Input.get_action_strength("ui_right") - Input.get_action_strength("ui_left")
	input.y = Input.get_action_strength("ui_down") - Input.get_action_strength("ui_up")
	input += touch_vector
	input = input.limit_length(1.0)
	var local_move := Vector3(input.x, 0, input.y)
	var direction := player.global_transform.basis * local_move
	player.velocity.x = direction.x * PLAYER_SPEED
	player.velocity.z = direction.z * PLAYER_SPEED
	player.velocity.y -= 24.0 * delta
	player.move_and_slide()
	player.position.x = clampf(player.position.x, -ARENA_RADIUS + 1.0, ARENA_RADIUS - 1.0)
	player.position.z = clampf(player.position.z, -ARENA_RADIUS + 1.0, ARENA_RADIUS - 1.0)
	if firing and fire_clock <= 0.0:
		fire()
	spawn_clock -= delta
	if spawn_clock <= 0.0 and enemies.size() < mini(MAX_ENEMIES, 3 + wave):
		_spawn_enemy()
		spawn_clock = maxf(0.7, 2.2 - float(wave) * 0.12)
	_update_enemies(delta)
	_update_hud()

func fire() -> void:
	if fire_clock > 0.0 or game_over:
		return
	fire_clock = FIRE_DELAY
	energy = maxf(0.0, energy - 6.0)
	var from := camera.global_position
	var to := from - camera.global_transform.basis.z * 45.0
	var query := PhysicsRayQueryParameters3D.create(from, to)
	query.exclude = [player.get_rid()]
	var hit := get_world_3d().direct_space_state.intersect_ray(query)
	var finish: Vector3 = to if hit.is_empty() else hit["position"]
	_spawn_beam(from, finish)
	if not hit.is_empty():
		var collider: Object = hit["collider"]
		if collider is Node3D and (collider as Node3D).is_in_group("drones"):
			_damage_enemy(collider as Node3D, 34)

func _spawn_beam(start: Vector3, finish: Vector3) -> void:
	var beam := MeshInstance3D.new()
	var cylinder := CylinderMesh.new()
	cylinder.top_radius = 0.025
	cylinder.bottom_radius = 0.025
	cylinder.height = start.distance_to(finish)
	beam.mesh = cylinder
	var material := StandardMaterial3D.new()
	material.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	material.albedo_color = Color(0.15, 0.9, 1.0)
	material.emission_enabled = true
	material.emission = Color(0.05, 0.85, 1.0)
	material.emission_energy_multiplier = 4.0
	beam.material_override = material
	add_child(beam)
	beam.global_position = (start + finish) * 0.5
	beam.look_at(finish, Vector3.UP)
	beam.rotate_object_local(Vector3.RIGHT, PI / 2.0)
	var timer := get_tree().create_timer(0.075)
	timer.timeout.connect(_free_beam.bind(beam))

func _free_beam(beam: Node3D) -> void:
	if is_instance_valid(beam):
		beam.queue_free()

func _spawn_enemy() -> void:
	var drone := CharacterBody3D.new()
	drone.name = "Sentinel"
	drone.add_to_group("drones")
	var angle := randf() * TAU
	var radius := randf_range(9.0, 15.0)
	drone.position = Vector3(cos(angle) * radius, 0.85, sin(angle) * radius)
	var mesh_node := MeshInstance3D.new()
	var mesh := SphereMesh.new()
	mesh.radius = 0.55
	mesh.height = 1.1
	mesh_node.mesh = mesh
	var mat := StandardMaterial3D.new()
	mat.albedo_color = Color(0.28, 0.025, 0.13)
	mat.emission_enabled = true
	mat.emission = Color(1.0, 0.025, 0.18)
	mat.emission_energy_multiplier = 2.1
	mesh_node.material_override = mat
	drone.add_child(mesh_node)
	var eye := MeshInstance3D.new()
	var eye_mesh := SphereMesh.new()
	eye_mesh.radius = 0.13
	eye_mesh.height = 0.26
	eye.mesh = eye_mesh
	var eye_mat := StandardMaterial3D.new()
	eye_mat.albedo_color = Color(1, 0.35, 0.1)
	eye_mat.emission_enabled = true
	eye_mat.emission = Color(1, 0.08, 0.02)
	eye_mat.emission_energy_multiplier = 3.0
	eye.material_override = eye_mat
	eye.position = Vector3(0, 0.1, -0.48)
	drone.add_child(eye)
	var collision := CollisionShape3D.new()
	var shape := SphereShape3D.new()
	shape.radius = 0.58
	collision.shape = shape
	drone.add_child(collision)
	drone.set_meta("hp", 68 + wave * 8)
	drone.set_meta("attack_clock", 0.6)
	add_child(drone)
	enemies.append(drone)

func _update_enemies(delta: float) -> void:
	for index in range(enemies.size() - 1, -1, -1):
		var drone: Node3D = enemies[index]
		if not is_instance_valid(drone):
			enemies.remove_at(index)
			continue
		var toward: Vector3 = player.global_position - drone.global_position
		toward.y = 0.0
		var distance: float = toward.length()
		if distance > 2.2:
			drone.velocity = toward.normalized() * (2.1 + float(wave) * 0.08)
			drone.move_and_slide()
		else:
			var cooldown: float = float(drone.get_meta("attack_clock")) - delta
			if cooldown <= 0.0:
				hp = maxi(0, hp - 8)
				drone.set_meta("attack_clock", 0.8)
				if hp == 0:
					_end_game()
			else:
				drone.set_meta("attack_clock", cooldown)
		if distance > 0.01:
			drone.look_at(Vector3(player.global_position.x, drone.global_position.y, player.global_position.z), Vector3.UP)

func _damage_enemy(drone: Node3D, damage: int) -> void:
	var hp_left: int = int(drone.get_meta("hp")) - damage
	if hp_left <= 0:
		enemies.erase(drone)
		drone.queue_free()
		score += 100
		kills_this_wave += 1
		if kills_this_wave >= 6 + wave * 2:
			wave += 1
			kills_this_wave = 0
			hp = mini(100, hp + 18)
	else:
		drone.set_meta("hp", hp_left)

func _update_hud() -> void:
	if not is_instance_valid(hud):
		return
	hud.text = "VITALS  %03d     SHIELD  %03d\nSCORE   %06d   //   WAVE %02d" % [hp, int(energy), score, wave]
	status.text = "SENTINELS: %02d  •  %s" % [enemies.size(), "REDEPLOY REQUIRED" if game_over else "ARENA LIVE"]

func _end_game() -> void:
	game_over = true
	firing = false
	status.text = "PILOT DOWN  •  SCORE %06d" % score

func _restart() -> void:
	get_tree().reload_current_scene()
