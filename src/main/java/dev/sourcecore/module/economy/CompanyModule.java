package dev.sourcecore.module.economy;

import dev.sourcecore.SourceCorePlugin;
import dev.sourcecore.command.SimpleCommand;
import dev.sourcecore.core.Module;
import dev.sourcecore.core.ServiceRegistry;
import dev.sourcecore.economy.CompanyService;
import dev.sourcecore.economy.CompanyService.Company;
import dev.sourcecore.economy.CompanyService.Product;
import dev.sourcecore.economy.CompanyService.Member;
import dev.sourcecore.economy.ItemCustodyService;
import dev.sourcecore.economy.ItemOperation;
import dev.sourcecore.gui.ItemBuilder;
import dev.sourcecore.gui.Menu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Company management migrated onto the unified SourceCore economy and database. */
public final class CompanyModule implements Module {
    private final SourceCorePlugin plugin;
    private CompanyService service;
    private ServiceRegistry.RegistrationHandle registration;
    private boolean active;
    private BukkitTask productionTask;
    private BukkitTask payrollTask;
    private BukkitTask dividendTask;
    private final AtomicBoolean productionInFlight = new AtomicBoolean();
    private final AtomicBoolean payrollInFlight = new AtomicBoolean();
    private final AtomicBoolean dividendInFlight = new AtomicBoolean();

    public CompanyModule(SourceCorePlugin plugin) { this.plugin = plugin; }

    @Override public String id() { return "company"; }
    @Override public Set<String> dependencies() { return Set.of("economy"); }

    @Override
    public void enable() {
        active = true;
        service = new CompanyService(plugin, plugin.api().economyLedger());
        registration = plugin.services().register(CompanyService.class, service, id());
        plugin.commands().register(id(), new CompanyCommand());

        productionTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!active || !productionInFlight.compareAndSet(false, true)) return;
            service.produce().whenComplete((count, failure) -> {
                productionInFlight.set(false);
                if (active && failure != null) plugin.getLogger().warning("Company production cycle failed: " + failure.getMessage());
            });
        }, 1200L, 1200L);

        long payrollTicks = Math.max(1L, Math.min(10080L,
                plugin.configs().get("economy.yml").getLong("companies.payroll-interval-minutes", 60L))) * 1200L;
        payrollTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!active || !payrollInFlight.compareAndSet(false, true)) return;
            service.payroll().whenComplete((count, failure) -> {
                payrollInFlight.set(false);
                if (!active) return;
                if (failure != null) plugin.getLogger().warning("Company payroll cycle failed: " + failure.getMessage());
                else if (count != null && count > 0) plugin.getLogger().info("Company salaries paid: " + count);
            });
        }, payrollTicks, payrollTicks);

        long dividendTicks = Math.max(1L, Math.min(8760L,
                plugin.configs().get("economy.yml").getLong("companies.dividend-interval-hours", 24L))) * 72000L;
        dividendTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!active || !dividendInFlight.compareAndSet(false, true)) return;
            service.autoDividends().whenComplete((count, failure) -> {
                dividendInFlight.set(false);
                if (!active) return;
                if (failure != null) plugin.getLogger().warning("Company automatic dividend cycle failed: " + failure.getMessage());
                else if (count != null && count > 0) plugin.getLogger().info("Company automatic dividends processed: " + count);
            });
        }, dividendTicks, dividendTicks);
    }

    @Override
    public void disable() {
        active = false;
        if (productionTask != null) { productionTask.cancel(); productionTask = null; }
        if (payrollTask != null) { payrollTask.cancel(); payrollTask = null; }
        if (dividendTask != null) { dividendTask.cancel(); dividendTask = null; }
        if (registration != null) { registration.close(); registration = null; }
        plugin.commands().unregisterAll(id());
        service = null;
    }

    private void openMain(Player player) {
        service.list().whenComplete((companies, failure) -> plugin.runSync(() -> {
            if (!active || !player.isOnline()) return;
            if (failure != null) { error(player, failure); return; }
            new CompanyMainMenu(player, companies).open();
        }));
    }

    private void openDetail(Player player, String id) {
        service.get(id).thenCompose(company -> {
            if (company == null) return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalArgumentException("Empresa no encontrada."));
            return service.balance(id).thenApply(balance -> new Object[]{company, balance});
        }).whenComplete((data, failure) -> plugin.runSync(() -> {
            if (!active || !player.isOnline()) return;
            if (failure != null) { error(player, failure); openMain(player); return; }
            new CompanyDetailMenu(player, (Company) data[0], (BigDecimal) data[1]).open();
        }));
    }

    private void openMembers(Player player, String id) {
        service.get(id).thenCombine(service.members(id), (company, members) ->
                new Object[]{company, members}).whenComplete((data, failure) -> plugin.runSync(() -> {
            if (!active || !player.isOnline()) return;
            if (failure != null) { error(player, failure); return; }
            Company company = (Company) data[0];
            @SuppressWarnings("unchecked")
            List<Member> members = (List<Member>) data[1];
            new CompanyMembersMenu(player, id, company.currency(), members).open();
        }));
    }

    private void openMember(Player player, String companyId, String currency, Member member) {
        new CompanyMemberMenu(player, companyId, currency, member).open();
    }

    private void promptSalary(Player player, String companyId, Member member) {
        plugin.menus().input().prompt(player, "Nuevo salario de " + member.name(), raw -> {
            BigDecimal salary;
            try { salary = new BigDecimal(raw); if (salary.signum() < 0) throw new NumberFormatException(); }
            catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Salario inválido.", NamedTextColor.RED));
                openMembers(player, companyId);
                return;
            }
            service.setSalary(player.getUniqueId(), companyId, member.uuid(), salary,
                    player.hasPermission("sourcecore.economy.company.admin"))
                    .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        if (!active || !player.isOnline()) return;
                        if (failure != null) error(player, failure);
                        else player.sendMessage(Component.text("Salario actualizado.", NamedTextColor.GREEN));
                        openMembers(player, companyId);
                    }));
        }, () -> openMembers(player, companyId));
    }

    private void toggleMemberFlag(Player player, String companyId, Member member, String flag) {
        service.toggleFlag(player.getUniqueId(), companyId, member.uuid(), flag,
                player.hasPermission("sourcecore.economy.company.admin"))
                .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                    if (!active || !player.isOnline()) return;
                    if (failure != null) error(player, failure);
                    openMembers(player, companyId);
                }));
    }


    private void openProducts(Player player, String companyId) {
        service.get(companyId).thenCombine(service.products(companyId, false),
                (company, products) -> new Object[]{company, products})
                .whenComplete((data, failure) -> plugin.runSync(() -> {
                    if (!active || !player.isOnline()) return;
                    if (failure != null) { error(player, failure); return; }
                    Company company = (Company) data[0];
                    @SuppressWarnings("unchecked")
                    List<Product> products = (List<Product>) data[1];
                    new CompanyProductsMenu(player, companyId, company.currency(), products).open();
                }));
    }


    private void openProduct(Player player, String companyId, String currency, Product product) {
        new CompanyProductMenu(player, companyId, currency, product).open();
    }

    private void promptProductPrice(Player player, String companyId, Product product) {
        plugin.menus().input().prompt(player, "Nuevo precio de " + product.name(), raw -> {
            BigDecimal price;
            try {
                price = new BigDecimal(raw.trim());
                if (price.signum() <= 0 || price.compareTo(new BigDecimal("1000000000000")) > 0)
                    throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Precio inválido.", NamedTextColor.RED));
                openProducts(player, companyId);
                return;
            }
            service.setProductPrice(player.getUniqueId(), product.id(), price,
                    player.hasPermission("sourcecore.economy.company.admin"))
                    .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        if (!active || !player.isOnline()) return;
                        if (failure != null) error(player, failure);
                        else player.sendMessage(Component.text("Precio actualizado.", NamedTextColor.GREEN));
                        openProducts(player, companyId);
                    }));
        }, () -> openProducts(player, companyId));
    }

    private void promptRestock(Player player, String companyId, Product product) {
        final ItemStack template;
        try {
            if (product.itemData() != null && !product.itemData().isBlank()) {
                byte[] bytes = Base64.getDecoder().decode(product.itemData());
                if (bytes.length == 0 || bytes.length > 1_048_576) throw new IllegalArgumentException("Payload inválido.");
                template = ItemStack.deserializeBytes(bytes);
            } else {
                Material material = Material.matchMaterial(product.material());
                if (material == null || !material.isItem() || material.isAir())
                    throw new IllegalArgumentException("Material inválido.");
                template = new ItemStack(material);
            }
            if (template == null || template.getType().isAir()
                    || !template.getType().name().equalsIgnoreCase(product.material()))
                throw new IllegalArgumentException("El objeto del producto no es válido.");
            template.setAmount(1);
        } catch (RuntimeException invalid) {
            player.sendMessage(Component.text("Este producto necesita corregir su objeto antes de reponerlo.", NamedTextColor.RED));
            plugin.getLogger().warning("Invalid company product item payload for product #" + product.id());
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held == null || held.getType().isAir() || !held.isSimilar(template)) {
            player.sendMessage(Component.text("Sostén en la mano principal el objeto exacto que vende este producto.", NamedTextColor.RED));
            return;
        }
        plugin.menus().input().prompt(player, "Cantidad a reponer (1-100000)", raw -> {
            int amount;
            try {
                amount = Integer.parseInt(raw.trim());
                if (amount < 1 || amount > 100_000) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                openProduct(player, companyId, product.currency(), product);
                return;
            }
            ItemCustodyService custody = plugin.services().find(ItemCustodyService.class).orElse(null);
            if (custody == null) {
                player.sendMessage(Component.text("El sistema de custodia de inventario no está disponible.", NamedTextColor.RED));
                return;
            }
            final ItemOperation operation;
            try {
                operation = custody.prepareRemoval(player, template, amount, "company-restock:" + product.id());
            } catch (RuntimeException failure) {
                player.sendMessage(Component.text("No se pudo reservar el inventario: " + failure.getMessage(), NamedTextColor.RED));
                return;
            }
            service.restockProduct(player, product.id(), operation, custody,
                    player.hasPermission("sourcecore.economy.company.admin"))
                    .whenComplete((ignored, failure) -> plugin.runSync(() -> {
                        if (!active || !player.isOnline()) return;
                        if (failure != null) error(player, failure);
                        else player.sendMessage(Component.text("Inventario de la empresa repuesto correctamente.", NamedTextColor.GREEN));
                        openProducts(player, companyId);
                    }));
        }, () -> openProducts(player, companyId));
    }

    private void promptBuyProduct(Player player, String companyId, Product product) {
        String itemData;
        try {
            org.bukkit.inventory.ItemStack template;
            if (product.itemData() != null && !product.itemData().isBlank()) {
                byte[] bytes = Base64.getDecoder().decode(product.itemData());
                if (bytes.length == 0 || bytes.length > 1_048_576) throw new IllegalArgumentException("Payload inválido.");
                template = org.bukkit.inventory.ItemStack.deserializeBytes(bytes);
            } else {
                Material material = Material.matchMaterial(product.material());
                if (material == null || !material.isItem() || material.isAir()) throw new IllegalArgumentException("Material inválido.");
                template = new org.bukkit.inventory.ItemStack(material);
            }
            if (template == null || template.getType().isAir() || !template.getType().isItem()
                    || !template.getType().name().equalsIgnoreCase(product.material())) {
                throw new IllegalArgumentException("El objeto del producto no es válido.");
            }
            template.setAmount(1);
            itemData = Base64.getEncoder().encodeToString(template.serializeAsBytes());
        } catch (RuntimeException invalid) {
            player.sendMessage(Component.text("Este producto necesita una corrección antes de poder venderse.", NamedTextColor.RED));
            plugin.getLogger().warning("Invalid company product item payload for product #" + product.id());
            return;
        }
        final String payload = itemData;
        plugin.menus().input().prompt(player, "Cantidad a comprar (1-64)", raw -> {
            int quantity;
            try { quantity = Integer.parseInt(raw); if (quantity < 1 || quantity > 64) throw new NumberFormatException(); }
            catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                openProducts(player, companyId);
                return;
            }
            String operationId = "company-purchase:" + player.getUniqueId() + ":" + product.id() + ":" + java.util.UUID.randomUUID();
            service.buyProduct(player.getUniqueId(), product.id(), quantity, payload, operationId)
                    .whenComplete((result, failure) -> plugin.runSync(() -> {
                        if (!active || !player.isOnline()) return;
                        if (failure != null) error(player, failure);
                        else if (result.result() == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS)
                            player.sendMessage(Component.text("Saldo insuficiente.", NamedTextColor.RED));
                        else player.sendMessage(Component.text("Compra completada: " + result.quantity()
                                + "x " + result.name() + " por "
                                + plugin.api().economy().format(result.currency(), result.total()), NamedTextColor.GREEN));
                        openProducts(player, companyId);
                    }));
        }, () -> openProducts(player, companyId));
    }

    private void promptAddProduct(Player player, String companyId) {
        plugin.menus().input().prompt(player, "Nombre del producto", name ->
                plugin.menus().input().prompt(player, "Material de Minecraft (ej. DIAMOND)", materialName -> {
                    org.bukkit.inventory.ItemStack template = null;
                    String serializedItem = "";
                    Material material;
                    if (materialName.trim().equalsIgnoreCase("mano")) {
                        org.bukkit.inventory.ItemStack hand = player.getInventory().getItemInMainHand();
                        if (hand == null || hand.getType().isAir()) {
                            player.sendMessage(Component.text("Debes sostener un objeto en la mano principal.", NamedTextColor.RED));
                            openProducts(player, companyId);
                            return;
                        }
                        template = hand.clone();
                        template.setAmount(1);
                        material = template.getType();
                        serializedItem = Base64.getEncoder().encodeToString(template.serializeAsBytes());
                    } else {
                        material = Material.matchMaterial(materialName.trim());
                    }
                    if (material == null || !material.isItem() || material.isAir()) {
                        player.sendMessage(Component.text("Material inválido.", NamedTextColor.RED));
                        openProducts(player, companyId);
                        return;
                    }
                    final String productData = serializedItem;
                    plugin.menus().input().prompt(player, "Precio unitario", rawPrice -> {
                        BigDecimal price;
                        try { price = new BigDecimal(rawPrice); if (price.signum() <= 0) throw new NumberFormatException(); }
                        catch (NumberFormatException invalid) {
                            player.sendMessage(Component.text("Precio inválido.", NamedTextColor.RED));
                            openProducts(player, companyId);
                            return;
                        }
                        service.addProduct(player.getUniqueId(), companyId, name, material.name(), productData,
                                price, 0, player.hasPermission("sourcecore.economy.company.admin"))
                                .whenComplete((productId, failure) -> plugin.runSync(() -> {
                                    if (!active || !player.isOnline()) return;
                                    if (failure != null) error(player, failure);
                                    else player.sendMessage(Component.text(
                                            "Producto creado sin stock. Usa «Reponer inventario» para depositar unidades desde tu inventario.",
                                            NamedTextColor.GREEN));
                                    openProducts(player, companyId);
                                }));
                    }, () -> openProducts(player, companyId));
                }, () -> openProducts(player, companyId)), () -> openProducts(player, companyId));
    }

    private void promptCreate(Player player) {
        if (!player.hasPermission("sourcecore.economy.company.create")) {
            plugin.messenger().error(player, "errors.no-permission");
            return;
        }
        plugin.menus().input().prompt(player, "Nombre de la empresa", name ->
                plugin.menus().input().prompt(player, "Ticker de 2 a 5 letras", ticker ->
                        service.create(player.getUniqueId(), player.getName(), name, ticker)
                                .whenComplete((id, failure) -> plugin.runSync(() -> {
                                    if (!active || !player.isOnline()) return;
                                    if (failure != null) error(player, failure);
                                    else openDetail(player, id);
                                })), () -> openMain(player)), () -> openMain(player));
    }

    private void promptMoney(Player player, Company company, boolean withdrawal) {
        String permission = withdrawal ? "sourcecore.economy.company.finance" : "sourcecore.economy.company.use";
        if (withdrawal && !player.hasPermission(permission)) {
            plugin.messenger().error(player, "errors.no-permission");
            return;
        }
        plugin.menus().input().prompt(player, "Cantidad en " + company.currency(), raw -> {
            BigDecimal amount;
            try {
                amount = new BigDecimal(raw);
                if (amount.signum() <= 0) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                player.sendMessage(Component.text("Cantidad inválida.", NamedTextColor.RED));
                openDetail(player, company.id());
                return;
            }
            var operation = withdrawal
                    ? service.withdraw(player.getUniqueId(), player.getName(), company.id(), amount, false)
                    : service.deposit(player.getUniqueId(), player.getName(), company.id(), amount, false);
            operation.whenComplete((result, failure) -> plugin.runSync(() -> {
                if (!active || !player.isOnline()) return;
                if (failure != null) error(player, failure);
                else if (result == dev.sourcecore.api.SourceCoreApi.EconomyOperationResult.INSUFFICIENT_FUNDS)
                    player.sendMessage(Component.text("Saldo insuficiente.", NamedTextColor.RED));
                else player.sendMessage(Component.text("Operación completada: " + result, NamedTextColor.GREEN));
                openDetail(player, company.id());
            }));
        }, () -> openDetail(player, company.id()));
    }

    private void error(CommandSender sender, Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        plugin.getLogger().warning("Company operation failed: " + cause.getMessage());
        sender.sendMessage(Component.text("No se pudo completar la operación: " + cause.getMessage(), NamedTextColor.RED));
    }

    private final class CompanyCommand extends SimpleCommand {
        private CompanyCommand() { super(plugin, "company", "sourcecore.economy.company", "companies"); }

        @Override
        protected void run(CommandSender sender, String label, String[] args) {
            if (args.length == 0) {
                Player player = requirePlayer(sender);
                if (player != null) openMain(player);
                return;
            }
            if (args[0].equalsIgnoreCase("list")) {
                service.list().whenComplete((companies, failure) -> plugin.runSync(() -> {
                    if (failure != null) error(sender, failure);
                    else if (companies.isEmpty()) sender.sendMessage("No hay empresas registradas.");
                    else {
                        sender.sendMessage("§6Empresas disponibles:");
                        for (Company company : companies) sender.sendMessage("§e" + company.ticker()
                                + " §7- §f" + company.name() + " §8[" + company.id() + "]");
                    }
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("create")) {
                Player player = requirePlayer(sender);
                if (player != null) promptCreate(player);
                return;
            }
            if (args[0].equalsIgnoreCase("mine")) {
                Player player = requirePlayer(sender);
                if (player == null) return;
                service.mine(player.getUniqueId()).whenComplete((companies, failure) -> plugin.runSync(() -> {
                    if (!active) return;
                    if (failure != null) error(player, failure);
                    else for (Company company : companies) player.sendMessage("§e" + company.ticker()
                            + " §7- §f" + company.name());
                }));
                return;
            }
            if (args[0].equalsIgnoreCase("info") && args.length == 2) {
                Player player = requirePlayer(sender);
                if (player != null) openDetail(player, args[1]);
                return;
            }
            sender.sendMessage("§eUso: /company [list|mine|create|info <empresa>]");
        }

        @Override
        protected List<String> complete(CommandSender sender, String[] args) {
            if (args.length == 1) return filter(args[0], List.of("list", "mine", "create", "info"));
            return List.of();
        }
    }

    private final class CompanyMainMenu extends Menu {
        private final List<Company> companies;
        private CompanyMainMenu(Player viewer, List<Company> companies) {
            super(plugin, viewer, 6);
            this.companies = companies;
        }
        @Override protected Component title() { return Component.text("Empresas", NamedTextColor.GOLD); }
        @Override protected void build() {
            set(4, ItemBuilder.of(Material.GOLD_BLOCK)
                    .name(Component.text("Directorio de empresas", NamedTextColor.GOLD))
                    .lore(List.of(Component.text("Empresas registradas: " + companies.size(), NamedTextColor.GRAY))).build(), null);
            int[] slots = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};
            for (int i=0;i<Math.min(slots.length,companies.size());i++) {
                Company company=companies.get(i);
                Material icon=Material.matchMaterial(company.icon());
                if(icon==null||!icon.isItem()||icon.isAir()) icon=Material.GOLD_BLOCK;
                set(slots[i], ItemBuilder.of(icon)
                        .name(Component.text(company.name(),NamedTextColor.YELLOW))
                        .lore(List.of(Component.text("Ticker: "+company.ticker(),NamedTextColor.GRAY),
                                Component.text("Industria: "+company.industry(),NamedTextColor.GRAY),
                                Component.text("ID: "+company.id(),NamedTextColor.DARK_GRAY),
                                Component.text("Pulsa para abrir",NamedTextColor.GREEN))).build(),
                        click -> openDetail(viewer,company.id()));
            }
            if(viewer.hasPermission("sourcecore.economy.company.create")) {
                set(49,ItemBuilder.of(Material.EMERALD).name(Component.text("Crear empresa",NamedTextColor.GREEN))
                        .lore(Component.text("Registra una nueva empresa",NamedTextColor.GRAY)).build(),
                        click -> promptCreate(viewer));
            }
            closeButton(53);
            fillEmpty();
        }
    }

    private final class CompanyDetailMenu extends Menu {
        private final Company company;
        private final BigDecimal balance;
        private CompanyDetailMenu(Player viewer, Company company, BigDecimal balance) {
            super(plugin,viewer,3);
            this.company=company; this.balance=balance;
        }
        @Override protected Component title() { return Component.text(company.name(),NamedTextColor.GOLD); }
        @Override protected void build() {
            set(4,ItemBuilder.of(Material.GOLD_BLOCK).name(Component.text(company.name(),NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Ticker: "+company.ticker(),NamedTextColor.GRAY),
                            Component.text("Industria: "+company.industry(),NamedTextColor.GRAY),
                            Component.text("Saldo: "+plugin.api().economy().format(company.currency(),balance),NamedTextColor.GREEN),
                            Component.text("Acciones: "+company.totalShares()+" | Precio: "+company.price(),NamedTextColor.GRAY))).build(),null);
            set(10,ItemBuilder.of(Material.PLAYER_HEAD).name(Component.text("Miembros",NamedTextColor.AQUA))
                    .lore(Component.text("Consultar la plantilla de la empresa",NamedTextColor.GRAY)).build(),
                    click -> openMembers(viewer,company.id()));
            set(12,ItemBuilder.of(Material.CHEST).name(Component.text("Depositar",NamedTextColor.GREEN))
                    .lore(Component.text("Añadir fondos a la empresa",NamedTextColor.GRAY)).build(),
                    click -> promptMoney(viewer,company,false));
            if(viewer.hasPermission("sourcecore.economy.company.finance")) {
                set(14,ItemBuilder.of(Material.HOPPER).name(Component.text("Retirar",NamedTextColor.YELLOW))
                        .lore(Component.text("Retirar fondos de la empresa",NamedTextColor.GRAY)).build(),
                        click -> promptMoney(viewer,company,true));
            }
            set(16,ItemBuilder.of(Material.BARREL).name(Component.text("Productos",NamedTextColor.AQUA))
                    .lore(Component.text("Catálogo y producción de la empresa",NamedTextColor.GRAY)).build(),
                    click -> openProducts(viewer,company.id()));
            set(18,ItemBuilder.of(Material.ARROW).name(Component.text("Volver",NamedTextColor.YELLOW)).build(),
                    click -> openMain(viewer));
            closeButton(26);
        }
    }


    private final class CompanyProductsMenu extends Menu {
        private final String companyId;
        private final String currency;
        private final List<Product> products;
        private int page;
        private CompanyProductsMenu(Player viewer, String companyId, String currency, List<Product> products) {
            super(plugin, viewer, 3);
            this.companyId = companyId;
            this.currency = currency;
            this.products = products;
        }
        @Override protected Component title() { return Component.text("Productos · " + companyId, NamedTextColor.GOLD); }
        @Override protected void build() {
            int[] slots = {10,11,12,13,14,15,16};
            int pages = Math.max(1, (products.size() + slots.length - 1) / slots.length);
            page = Math.max(0, Math.min(page, pages - 1));
            int start = page * slots.length;
            for (int i = 0; i < slots.length && start + i < products.size(); i++) {
                Product product = products.get(start + i);
                Material icon = Material.matchMaterial(product.material());
                if (icon == null || !icon.isItem() || icon.isAir()) icon = Material.BARRIER;
                set(slots[i], ItemBuilder.of(icon)
                        .name(Component.text(product.name(), NamedTextColor.YELLOW))
                        .lore(List.of(Component.text("ID: #" + product.id(), NamedTextColor.DARK_GRAY),
                                Component.text("Material: " + product.material(), NamedTextColor.GRAY),
                                Component.text("Precio: " + plugin.api().economy().format(currency, product.price()), NamedTextColor.GREEN),
                                Component.text("Stock: " + product.stock(), NamedTextColor.GRAY))).build(),
                        click -> openProduct(viewer, companyId, currency, product));
            }
            if (products.isEmpty()) {
                set(13, ItemBuilder.of(Material.BARRIER).name(Component.text("Sin productos", NamedTextColor.RED)).build(), null);
            }
            if (page > 0) {
                set(20, ItemBuilder.of(Material.ARROW).name(Component.text("Página anterior", NamedTextColor.YELLOW))
                        .lore(Component.text((page + 1) + " / " + pages, NamedTextColor.GRAY)).build(),
                        click -> { page--; refresh(); });
            }
            if (page + 1 < pages) {
                set(24, ItemBuilder.of(Material.ARROW).name(Component.text("Página siguiente", NamedTextColor.YELLOW))
                        .lore(Component.text((page + 1) + " / " + pages, NamedTextColor.GRAY)).build(),
                        click -> { page++; refresh(); });
            }
            set(22, ItemBuilder.of(Material.EMERALD).name(Component.text("Añadir producto", NamedTextColor.GREEN))
                    .lore(Component.text("Registrar un producto para esta empresa", NamedTextColor.GRAY)).build(),
                    click -> promptAddProduct(viewer, companyId));
            set(18, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> openDetail(viewer, companyId));
            closeButton(26);
        }
    }

    private final class CompanyProductMenu extends Menu {
        private final String companyId;
        private final String currency;
        private final Product product;

        private CompanyProductMenu(Player viewer, String companyId, String currency, Product product) {
            super(plugin, viewer, 3);
            this.companyId = companyId;
            this.currency = currency;
            this.product = product;
        }

        @Override protected Component title() {
            return Component.text("Producto · " + product.name(), NamedTextColor.GOLD);
        }

        @Override
        protected void build() {
            Material material = Material.matchMaterial(product.material());
            if (material == null || !material.isItem() || material.isAir()) material = Material.BARRIER;
            set(4, ItemBuilder.of(material)
                    .name(Component.text(product.name(), NamedTextColor.YELLOW))
                    .lore(List.of(
                            Component.text("ID: #" + product.id(), NamedTextColor.DARK_GRAY),
                            Component.text("Precio: " + plugin.api().economy().format(currency, product.price()), NamedTextColor.GREEN),
                            Component.text("Stock: " + product.stock(), NamedTextColor.GRAY)))
                    .build(), null);
            set(10, ItemBuilder.of(Material.GOLD_INGOT)
                    .name(Component.text("Cambiar precio", NamedTextColor.YELLOW))
                    .lore(Component.text("Solo miembros autorizados pueden modificarlo.", NamedTextColor.GRAY))
                    .build(), click -> promptProductPrice(viewer, companyId, product));
            set(12, ItemBuilder.of(Material.CHEST)
                    .name(Component.text("Reponer inventario", NamedTextColor.GOLD))
                    .lore(Component.text("Deposita objetos reales desde tu inventario.", NamedTextColor.GRAY))
                    .build(), click -> promptRestock(viewer, companyId, product));
            set(14, ItemBuilder.of(Material.EMERALD)
                    .name(Component.text("Comprar", NamedTextColor.GREEN))
                    .lore(Component.text("Comprar este producto.", NamedTextColor.GRAY))
                    .build(), click -> promptBuyProduct(viewer, companyId, product));
            set(18, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> openProducts(viewer, companyId));
            closeButton(26);
        }
    }

    private final class CompanyMembersMenu extends Menu {
        private final String companyId;
        private final String currency;
        private final List<Member> members;
        private CompanyMembersMenu(Player viewer, String companyId, String currency, List<Member> members) {
            super(plugin, viewer, 3);
            this.companyId = companyId;
            this.currency = currency;
            this.members = members;
        }
        @Override protected Component title() { return Component.text("Miembros · " + companyId, NamedTextColor.GOLD); }
        @Override protected void build() {
            int[] slots = {10,11,12,13,14,15,16,19,20,21,22,23,24,25};
            for (int i = 0; i < Math.min(slots.length, members.size()); i++) {
                Member member = members.get(i);
                set(slots[i], ItemBuilder.of(Material.PLAYER_HEAD)
                        .name(Component.text(member.name(), NamedTextColor.YELLOW))
                        .lore(List.of(Component.text(member.role(), NamedTextColor.GRAY),
                                Component.text("Salario: " + plugin.api().economy().format(currency, member.salary()), NamedTextColor.GREEN),
                                Component.text("Pulsa para administrar", NamedTextColor.AQUA))).build(),
                        click -> openMember(viewer, companyId, currency, member));
            }
            set(18, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> openDetail(viewer, companyId));
            closeButton(26);
        }
    }

    private final class CompanyMemberMenu extends Menu {
        private final String companyId;
        private final String currency;
        private final Member member;
        private CompanyMemberMenu(Player viewer, String companyId, String currency, Member member) {
            super(plugin, viewer, 3);
            this.companyId = companyId;
            this.currency = currency;
            this.member = member;
        }
        @Override protected Component title() { return Component.text("Administrar · " + member.name(), NamedTextColor.GOLD); }
        @Override protected void build() {
            set(4, ItemBuilder.of(Material.PLAYER_HEAD)
                    .name(Component.text(member.name(), NamedTextColor.YELLOW))
                    .lore(List.of(Component.text("Cargo: " + member.role(), NamedTextColor.GRAY),
                            Component.text("Salario: " + plugin.api().economy().format(currency, member.salary()), NamedTextColor.GREEN)))
                    .build(), null);
            if (!"CEO".equals(member.role())) {
                set(10, ItemBuilder.of(Material.GOLD_INGOT).name(Component.text("Cambiar salario", NamedTextColor.GREEN))
                        .lore(Component.text("Configurar la nómina del miembro", NamedTextColor.GRAY)).build(),
                        click -> promptSalary(viewer, companyId, member));
                String[] flags = {"HIRE","FIRE","SALARY","PRODUCTS","FINANCE","DIVIDENDS","ACCOUNTING","SELL"};
                int[] slots = {11,12,13,14,15,16,19,20};
                for (int i = 0; i < flags.length; i++) {
                    String flag = flags[i];
                    boolean enabled = member.has(flag);
                    set(slots[i], ItemBuilder.of(enabled ? Material.LIME_DYE : Material.GRAY_DYE)
                            .name(Component.text(flag, enabled ? NamedTextColor.GREEN : NamedTextColor.RED))
                            .lore(Component.text(enabled ? "Activo · pulsa para revocar" : "Inactivo · pulsa para conceder", NamedTextColor.GRAY))
                            .build(), click -> toggleMemberFlag(viewer, companyId, member, flag));
                }
            }
            set(18, ItemBuilder.of(Material.ARROW).name(Component.text("Volver", NamedTextColor.YELLOW)).build(),
                    click -> openMembers(viewer, companyId));
            closeButton(26);
        }
    }
}
