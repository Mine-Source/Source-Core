package dev.sourcecore.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/** Migraciones versionadas del esquema SQLite. Nunca se modifican migraciones ya publicadas. */
public final class Migrations {

    public record Migration(int version, List<String> statements) {
    }

    public static final List<Migration> ALL = List.of(
            new Migration(1, List.of(
                    "CREATE TABLE IF NOT EXISTS player_data ("
                            + "uuid TEXT PRIMARY KEY,"
                            + "name TEXT NOT NULL,"
                            + "name_lower TEXT NOT NULL,"
                            + "language TEXT,"
                            + "ptime INTEGER NOT NULL DEFAULT -1,"
                            + "ptime_relative INTEGER NOT NULL DEFAULT 0,"
                            + "pweather TEXT,"
                            + "hide_players INTEGER NOT NULL DEFAULT 0,"
                            + "sounds INTEGER NOT NULL DEFAULT 1,"
                            + "notifications INTEGER NOT NULL DEFAULT 1,"
                            + "actionbar INTEGER NOT NULL DEFAULT 1,"
                            + "first_join INTEGER NOT NULL DEFAULT 0,"
                            + "last_seen INTEGER NOT NULL DEFAULT 0,"
                            + "playtime_ticks INTEGER NOT NULL DEFAULT 0)",
                    "CREATE INDEX IF NOT EXISTS idx_player_name_lower ON player_data(name_lower)")),
            new Migration(2, List.of(
                    "CREATE TABLE IF NOT EXISTS alerts ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "created_at INTEGER NOT NULL,"
                            + "category TEXT NOT NULL,"
                            + "severity TEXT NOT NULL,"
                            + "message TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_alerts_created ON alerts(created_at)")),
            new Migration(3, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_accounts ("
                            + "account_id TEXT NOT NULL,"
                            + "currency_id TEXT NOT NULL,"
                            + "balance TEXT NOT NULL,"
                            + "updated_at INTEGER NOT NULL,"
                            + "PRIMARY KEY(account_id, currency_id))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_transactions ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "operation_id TEXT NOT NULL UNIQUE,"
                            + "from_account TEXT NOT NULL,"
                            + "to_account TEXT NOT NULL,"
                            + "currency_id TEXT NOT NULL,"
                            + "amount TEXT NOT NULL,"
                            + "reason TEXT NOT NULL,"
                            + "created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_account_currency "
                            + "ON sourcecore_economy_transactions(currency_id, from_account, to_account)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_created "
                            + "ON sourcecore_economy_transactions(created_at)")),
            new Migration(4, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_currencies ("
                            + "id TEXT PRIMARY KEY,"
                            + "name TEXT NOT NULL,"
                            + "symbol TEXT NOT NULL,"
                            + "decimals INTEGER NOT NULL,"
                            + "start_balance TEXT NOT NULL,"
                            + "transferable INTEGER NOT NULL,"
                            + "is_default INTEGER NOT NULL,"
                            + "updated_at INTEGER NOT NULL)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_single_default "
                            + "ON sourcecore_economy_currencies(is_default) WHERE is_default=1",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_currency_name "
                            + "ON sourcecore_economy_currencies(name COLLATE NOCASE)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_currency_symbol "
                            + "ON sourcecore_economy_currencies(symbol COLLATE NOCASE)")),
            new Migration(5, List.of(
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN operation_type TEXT NOT NULL DEFAULT 'TRANSFER'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN fee TEXT NOT NULL DEFAULT '0'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN tax TEXT NOT NULL DEFAULT '0'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN legacy_id TEXT",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_legacy_transaction "
                            + "ON sourcecore_economy_transactions(legacy_id) WHERE legacy_id IS NOT NULL",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_audit ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "legacy_id TEXT UNIQUE,"
                            + "created_at INTEGER NOT NULL,"
                            + "actor TEXT NOT NULL,"
                            + "action TEXT NOT NULL,"
                            + "target TEXT NOT NULL,"
                            + "detail TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_audit_created "
                            + "ON sourcecore_economy_audit(created_at)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_imports ("
                            + "source_key TEXT PRIMARY KEY,"
                            + "fingerprint TEXT NOT NULL,"
                            + "imported_at INTEGER NOT NULL,"
                            + "currencies INTEGER NOT NULL,"
                            + "balances INTEGER NOT NULL,"
                            + "transactions INTEGER NOT NULL,"
                            + "audit_rows INTEGER NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_legacy_balances ("
                            + "owner_type TEXT NOT NULL,"
                            + "owner_id TEXT NOT NULL,"
                            + "currency_id TEXT NOT NULL,"
                            + "balance TEXT NOT NULL,"
                            + "PRIMARY KEY(owner_type,owner_id,currency_id))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_legacy_inventory ("
                            + "table_name TEXT PRIMARY KEY,"
                            + "row_count INTEGER NOT NULL,"
                            + "status TEXT NOT NULL,"
                            + "recorded_at INTEGER NOT NULL)")),
            new Migration(6, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_from_history "
                            + "ON sourcecore_economy_transactions(from_account,currency_id,id DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_to_history "
                            + "ON sourcecore_economy_transactions(to_account,currency_id,id DESC)")),
            new Migration(7, List.of(
                    "ALTER TABLE sourcecore_economy_currencies ADD COLUMN color TEXT NOT NULL DEFAULT '&e'")),
            new Migration(8, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_tax_brackets ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "kind TEXT NOT NULL,"
                            + "currency TEXT NOT NULL,"
                            + "min_amount TEXT NOT NULL,"
                            + "rate TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_tax_brackets "
                            + "ON sourcecore_economy_tax_brackets(kind,currency)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_tax_exemptions ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "subject TEXT NOT NULL,"
                            + "kind TEXT NOT NULL,"
                            + "note TEXT NOT NULL,"
                            + "UNIQUE(subject,kind))")),
            new Migration(9, List.of(
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN players INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN tax_brackets INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN tax_exemptions INTEGER NOT NULL DEFAULT 0")),
            new Migration(10, List.of(
                    "ALTER TABLE sourcecore_economy_accounts ADD COLUMN balance_sort TEXT NOT NULL DEFAULT '00000000000000000000000000000000'",
                    "ALTER TABLE sourcecore_economy_transactions ADD COLUMN target_balance TEXT")),
            new Migration(11, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_top "
                            + "ON sourcecore_economy_accounts(currency_id,balance_sort DESC,account_id)")),
            new Migration(12, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_pending_items ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,owner TEXT,item_data TEXT,amount INTEGER,"
                            + "source TEXT,ts INTEGER,delivery_key TEXT,claim_token TEXT,"
                            + "claim_amount INTEGER NOT NULL DEFAULT 0,claim_baseline INTEGER NOT NULL DEFAULT 0,"
                            + "claimed_at INTEGER NOT NULL DEFAULT 0)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_pending_delivery "
                            + "ON sourcecore_economy_pending_items(delivery_key) WHERE delivery_key IS NOT NULL",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_pending_claim "
                            + "ON sourcecore_economy_pending_items(claim_token) WHERE claim_token IS NOT NULL",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_pending_owner "
                            + "ON sourcecore_economy_pending_items(owner)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_mailbox_receipts ("
                            + "operation_id TEXT PRIMARY KEY,owner TEXT NOT NULL,payload_hash TEXT NOT NULL,"
                            + "amount INTEGER NOT NULL,source TEXT NOT NULL,created INTEGER NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_item_operations ("
                            + "operation_id TEXT PRIMARY KEY,owner TEXT NOT NULL,payload_hash TEXT NOT NULL,"
                            + "amount INTEGER NOT NULL,baseline INTEGER NOT NULL,source TEXT NOT NULL,"
                            + "state TEXT NOT NULL,created INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_item_operations "
                            + "ON sourcecore_economy_item_operations(owner,state)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_analytics ("
                            + "ts INTEGER NOT NULL,currency TEXT NOT NULL,supply TEXT,players TEXT,banks TEXT,"
                            + "companies TEXT,treasury TEXT,escrow TEXT,tx_count INTEGER,tx_volume TEXT,accounts INTEGER,"
                            + "PRIMARY KEY(ts,currency))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_alerts ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,level TEXT,kind TEXT,"
                            + "message TEXT,ack INTEGER DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_notifications ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,uuid TEXT,ts INTEGER,key TEXT,args TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_notifications_uuid "
                            + "ON sourcecore_economy_notifications(uuid)")),
            new Migration(13, List.of(
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN pending_items INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN mailbox_receipts INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN item_operations INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN analytics INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN alerts INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN notifications INTEGER NOT NULL DEFAULT 0")),
            new Migration(14, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_treasury_budgets (id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT UNIQUE,currency TEXT,allocated TEXT,spent TEXT,created INTEGER)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_treasury_projects (id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,description TEXT,currency TEXT,cost TEXT,payee_type TEXT,payee_id TEXT,creator TEXT,created INTEGER,voting_ends INTEGER,status TEXT,yes_votes INTEGER DEFAULT 0,no_votes INTEGER DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_treasury_votes (project_id INTEGER,voter TEXT,vote INTEGER,ts INTEGER,PRIMARY KEY(project_id,voter))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_subsidies (id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,target_type TEXT,target_id TEXT,currency TEXT,amount TEXT,interval_min INTEGER,last_paid INTEGER,active INTEGER DEFAULT 1,budget_id INTEGER DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_rewards (id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,trigger_type TEXT,trigger_key TEXT,currency TEXT,amount TEXT,source TEXT,cooldown_sec INTEGER DEFAULT 0,active INTEGER DEFAULT 1)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_reward_cooldowns (reward_id INTEGER,player TEXT,last INTEGER,PRIMARY KEY(reward_id,player))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_markets (id TEXT PRIMARY KEY,name TEXT,icon TEXT,currency TEXT,tax_pct TEXT DEFAULT '0',commission_pct TEXT DEFAULT '0',permission TEXT,open_min INTEGER DEFAULT -1,close_min INTEGER DEFAULT -1,days TEXT DEFAULT '',rot_enabled INTEGER DEFAULT 0,rot_size INTEGER DEFAULT 10,rot_interval_min INTEGER DEFAULT 60,last_rot INTEGER DEFAULT 0,enabled INTEGER DEFAULT 1,discount_pct TEXT DEFAULT '0',is_shop INTEGER DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_market_categories (market TEXT,id TEXT,name TEXT,icon TEXT,sort INTEGER DEFAULT 0,PRIMARY KEY(market,id))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_market_products (id INTEGER PRIMARY KEY AUTOINCREMENT,market TEXT,category TEXT,material TEXT,item_data TEXT,name TEXT,buy_price TEXT,sell_price TEXT,stock INTEGER DEFAULT -1,max_stock INTEGER DEFAULT -1,restock_per_hour INTEGER DEFAULT 0,last_restock INTEGER DEFAULT 0,discount_pct TEXT DEFAULT '0',limit_per_player INTEGER DEFAULT 0,limit_hours INTEGER DEFAULT 24,permission TEXT,active INTEGER DEFAULT 1,in_rotation INTEGER DEFAULT 1)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_market_products ON sourcecore_economy_market_products(market,category)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_market_limits (product_id INTEGER,player TEXT,window_start INTEGER,count INTEGER,PRIMARY KEY(product_id,player))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_auctions (id INTEGER PRIMARY KEY AUTOINCREMENT,seller TEXT,seller_name TEXT,item_data TEXT,material TEXT,item_name TEXT,amount INTEGER,category TEXT,currency TEXT,type TEXT,start_price TEXT,buy_now TEXT,current_bid TEXT,bidder TEXT,bidder_name TEXT,bid_count INTEGER DEFAULT 0,created INTEGER,ends INTEGER,extensions INTEGER DEFAULT 0,state TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auctions_state ON sourcecore_economy_auctions(state,ends)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auctions_seller ON sourcecore_economy_auctions(seller,state)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auctions_category ON sourcecore_economy_auctions(state,category)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_auction_bids (id INTEGER PRIMARY KEY AUTOINCREMENT,auction_id INTEGER,bidder TEXT,bidder_name TEXT,amount TEXT,ts INTEGER)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auction_bids ON sourcecore_economy_auction_bids(auction_id)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_auction_favorites (player TEXT,auction_id INTEGER,PRIMARY KEY(player,auction_id))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_bazaar_products (id TEXT PRIMARY KEY,name TEXT,material TEXT,category TEXT,currency TEXT,active INTEGER DEFAULT 1)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_bazaar_orders (id INTEGER PRIMARY KEY AUTOINCREMENT,product TEXT,owner TEXT,owner_name TEXT,side TEXT,price TEXT,pnum REAL,amount INTEGER,filled INTEGER DEFAULT 0,state TEXT,created INTEGER,updated INTEGER)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_bazaar_book ON sourcecore_economy_bazaar_orders(product,state,side,pnum)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_bazaar_owner ON sourcecore_economy_bazaar_orders(owner,state)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_bazaar_trades (id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,product TEXT,buyer TEXT,seller TEXT,price TEXT,qty INTEGER)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_bazaar_trades ON sourcecore_economy_bazaar_trades(product,ts)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_traders (id TEXT PRIMARY KEY,name TEXT,permission TEXT,enabled INTEGER DEFAULT 1,icon TEXT,ui TEXT DEFAULT 'AUTO')",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_trader_bindings (npc_key TEXT PRIMARY KEY,trader TEXT)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_trader_offers (id INTEGER PRIMARY KEY AUTOINCREMENT,trader TEXT,cost_item TEXT,cost_item_amt INTEGER DEFAULT 0,cost_money TEXT,cost_currency TEXT,res_item TEXT,res_item_amt INTEGER DEFAULT 0,res_money TEXT,res_currency TEXT,max_uses INTEGER DEFAULT 0,global_stock INTEGER DEFAULT -1,enabled INTEGER DEFAULT 1,sort INTEGER DEFAULT 0,cost_item2 TEXT,cost_item2_amt INTEGER DEFAULT 0,cooldown_sec INTEGER DEFAULT 0,permission TEXT,command TEXT)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_trader_uses (offer_id INTEGER,player TEXT,uses INTEGER,last_use INTEGER DEFAULT 0,PRIMARY KEY(offer_id,player))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_trade_log (id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,a TEXT,a_name TEXT,b TEXT,b_name TEXT,a_items TEXT,b_items TEXT,a_money TEXT,b_money TEXT,currency TEXT,status TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_trade_a ON sourcecore_economy_trade_log(a,ts)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_trade_b ON sourcecore_economy_trade_log(b,ts)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_pshops (id INTEGER PRIMARY KEY AUTOINCREMENT,owner TEXT,owner_name TEXT,name TEXT,description TEXT,icon TEXT,open INTEGER DEFAULT 1,currency TEXT,created INTEGER)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_pshop_items (id INTEGER PRIMARY KEY AUTOINCREMENT,shop_id INTEGER,item_data TEXT,material TEXT,item_name TEXT,price TEXT,stock INTEGER,sold INTEGER DEFAULT 0)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_pshop_items ON sourcecore_economy_pshop_items(shop_id)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_pshop_managers (shop_id INTEGER,uuid TEXT,name TEXT,PRIMARY KEY(shop_id,uuid))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_bank_accounts (id TEXT PRIMARY KEY,name TEXT,type TEXT,owner TEXT,currency TEXT,created INTEGER,interest_enabled INTEGER DEFAULT 1)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_bank_members (account TEXT,uuid TEXT,name TEXT,role TEXT,PRIMARY KEY(account,uuid))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_bank_members_uuid ON sourcecore_economy_bank_members(uuid)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_companies (id TEXT PRIMARY KEY,name TEXT,ticker TEXT UNIQUE,industry TEXT,description TEXT,kind TEXT,ceo TEXT,currency TEXT,total_shares INTEGER,price TEXT,prev_price TEXT,listed INTEGER DEFAULT 0,ipo_remaining INTEGER DEFAULT 0,ipo_price TEXT,auto_div_pct TEXT DEFAULT '0',created INTEGER,icon TEXT,active INTEGER DEFAULT 1)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_company_members (company TEXT,uuid TEXT,name TEXT,role TEXT,salary TEXT DEFAULT '0',flags TEXT DEFAULT '',hired INTEGER,PRIMARY KEY(company,uuid))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_company_members_uuid ON sourcecore_economy_company_members(uuid)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_company_products (id INTEGER PRIMARY KEY AUTOINCREMENT,company TEXT,kind TEXT,name TEXT,item_data TEXT,material TEXT,price TEXT,stock INTEGER DEFAULT 0,description TEXT,command TEXT,produce_amount INTEGER DEFAULT 0,produce_interval_min INTEGER DEFAULT 0,produce_cap INTEGER DEFAULT 0,last_produce INTEGER DEFAULT 0,active INTEGER DEFAULT 1)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_company_ledger (id INTEGER PRIMARY KEY AUTOINCREMENT,company TEXT,ts INTEGER,kind TEXT,amount TEXT,note TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_company_ledger ON sourcecore_economy_company_ledger(company,ts)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_holdings (owner TEXT,company TEXT,shares INTEGER,avg_cost TEXT,PRIMARY KEY(owner,company))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_stock_orders (id INTEGER PRIMARY KEY AUTOINCREMENT,product TEXT,owner TEXT,owner_name TEXT,side TEXT,price TEXT,pnum REAL,amount INTEGER,filled INTEGER DEFAULT 0,state TEXT,created INTEGER,updated INTEGER)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_stock_book ON sourcecore_economy_stock_orders(product,state,side,pnum)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_stock_owner ON sourcecore_economy_stock_orders(owner,state)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_stock_trades (id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,company TEXT,buyer TEXT,seller TEXT,price TEXT,qty INTEGER)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_stock_trades ON sourcecore_economy_stock_trades(company,ts)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_stock_history (company TEXT,ts INTEGER,price TEXT,volume INTEGER,PRIMARY KEY(company,ts))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_stock_index (ts INTEGER PRIMARY KEY,value TEXT,volume INTEGER)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_dividends (id INTEGER PRIMARY KEY AUTOINCREMENT,company TEXT,ts INTEGER,per_share TEXT,total TEXT,holders INTEGER)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_payroll_log (id INTEGER PRIMARY KEY AUTOINCREMENT,company TEXT,ts INTEGER,paid TEXT,unpaid TEXT,employees INTEGER)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_vault_items (owner TEXT NOT NULL,page INTEGER NOT NULL,slot INTEGER NOT NULL,item_data TEXT NOT NULL,PRIMARY KEY(owner,page,slot))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_vault_pages (owner TEXT NOT NULL,page INTEGER NOT NULL,ts INTEGER,PRIMARY KEY(owner,page))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_showcases (id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT UNIQUE,world TEXT NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,z INTEGER NOT NULL,yaw REAL DEFAULT 0,source TEXT NOT NULL DEFAULT 'AUCTION',market TEXT,product_ids TEXT,category TEXT,auction_type TEXT DEFAULT 'ALL',rotate_sec INTEGER DEFAULT 60,label INTEGER DEFAULT 1,enabled INTEGER DEFAULT 1,created INTEGER,creator TEXT)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_showcase_pos ON sourcecore_economy_showcases(world,x,y,z)")),
            new Migration(15, List.of(
                    "ALTER TABLE sourcecore_economy_imports ADD COLUMN domain_rows INTEGER NOT NULL DEFAULT 0")),
            new Migration(16, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_escrows ("
                            + "escrow_id TEXT PRIMARY KEY,owner_account TEXT NOT NULL,beneficiary_account TEXT,"
                            + "currency_id TEXT NOT NULL,amount TEXT NOT NULL,state TEXT NOT NULL,"
                            + "reason TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_escrows_owner "
                            + "ON sourcecore_economy_escrows(owner_account,state)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_escrows_state "
                            + "ON sourcecore_economy_escrows(state,updated_at)")),
            new Migration(17, List.of(
                    "ALTER TABLE sourcecore_economy_auctions ADD COLUMN current_escrow_id TEXT",
                    "ALTER TABLE sourcecore_economy_auction_bids ADD COLUMN escrow_id TEXT",
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_auction_operations ("
                            + "operation_id TEXT PRIMARY KEY,auction_id INTEGER NOT NULL,kind TEXT NOT NULL,"
                            + "actor TEXT NOT NULL,escrow_id TEXT,previous_escrow_id TEXT,amount TEXT,"
                            + "currency TEXT,payload_hash TEXT,expected_bid_count INTEGER,"
                            + "state TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,"
                            + "last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auction_ops_recovery "
                            + "ON sourcecore_economy_auction_operations(state,updated_at)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auction_ops_listing "
                            + "ON sourcecore_economy_auction_operations(auction_id,created_at)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_economy_auction_one_pending_op "
                            + "ON sourcecore_economy_auction_operations(auction_id) "
                            + "WHERE state IN ('PREPARED','FUNDS_RESERVED','APPLIED','DELIVERY_PENDING')")),
            new Migration(18, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_minions ("
                            + "id TEXT PRIMARY KEY,owner TEXT NOT NULL,world TEXT NOT NULL,x INTEGER NOT NULL,"
                            + "y INTEGER NOT NULL,z INTEGER NOT NULL,type TEXT NOT NULL,level INTEGER NOT NULL DEFAULT 1,"
                            + "interval_seconds INTEGER NOT NULL,resource TEXT NOT NULL,amount_per_cycle INTEGER NOT NULL,"
                            + "last_processed_cycle INTEGER NOT NULL DEFAULT 0,enabled INTEGER NOT NULL DEFAULT 1,"
                            + "created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minions_owner ON sourcecore_minions(owner,enabled)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minions_world ON sourcecore_minions(world,x,y,z)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_minion_operations ("
                            + "operation_id TEXT PRIMARY KEY,minion_id TEXT NOT NULL,cycle INTEGER NOT NULL,"
                            + "state TEXT NOT NULL,created_at INTEGER NOT NULL,UNIQUE(minion_id,cycle))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minion_ops_state "
                            + "ON sourcecore_minion_operations(state,created_at)")),
            new Migration(19, List.of(
                    "DROP INDEX IF EXISTS idx_sourcecore_minions_world",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_minions_world ON sourcecore_minions(world,x,y,z)")),
            new Migration(20, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_minion_purchases ("
                            + "purchase_id TEXT PRIMARY KEY,owner TEXT NOT NULL,minion_id TEXT NOT NULL UNIQUE,"
                            + "type TEXT NOT NULL,currency TEXT NOT NULL,amount TEXT NOT NULL,escrow_id TEXT NOT NULL UNIQUE,"
                            + "state TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minion_purchases_recovery "
                            + "ON sourcecore_minion_purchases(state,created_at)")),
            new Migration(21, List.of(
                    "DROP INDEX IF EXISTS idx_sourcecore_economy_auction_one_pending_op",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auction_pending_lookup "
                            + "ON sourcecore_economy_auction_operations(auction_id,state,created_at)")),
            new Migration(22, List.of(
                    "ALTER TABLE sourcecore_minions ADD COLUMN next_cycle_at INTEGER NOT NULL DEFAULT 0",
                    "UPDATE sourcecore_minions SET next_cycle_at=created_at+((last_processed_cycle+1)*interval_seconds*1000) WHERE next_cycle_at=0",
                    "CREATE TABLE IF NOT EXISTS sourcecore_minion_upgrades ("
                            + "operation_id TEXT PRIMARY KEY,minion_id TEXT NOT NULL,owner TEXT NOT NULL,"
                            + "target_level INTEGER NOT NULL,amount_per_cycle INTEGER NOT NULL,interval_seconds INTEGER NOT NULL,"
                            + "currency TEXT NOT NULL,cost TEXT NOT NULL,state TEXT NOT NULL,"
                            + "created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT,"
                            + "UNIQUE(minion_id,target_level))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minion_upgrades_recovery "
                            + "ON sourcecore_minion_upgrades(state,updated_at)")),
            new Migration(23, List.of(
                    "ALTER TABLE sourcecore_minions ADD COLUMN stored_amount INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_minions ADD COLUMN storage_capacity INTEGER NOT NULL DEFAULT 576",
                    "CREATE TABLE IF NOT EXISTS sourcecore_minion_collections ("
                            + "collection_id TEXT PRIMARY KEY,minion_id TEXT NOT NULL,owner TEXT NOT NULL,"
                            + "resource TEXT NOT NULL,amount INTEGER NOT NULL,state TEXT NOT NULL,"
                            + "created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minion_collections_recovery "
                            + "ON sourcecore_minion_collections(state,created_at)")),
            new Migration(24, List.of(
                    "ALTER TABLE sourcecore_minion_upgrades ADD COLUMN storage_capacity INTEGER NOT NULL DEFAULT 576")),
            new Migration(25, List.of(
                    "ALTER TABLE sourcecore_minions ADD COLUMN fuel_until INTEGER NOT NULL DEFAULT 0",
                    "CREATE TABLE IF NOT EXISTS sourcecore_minion_fuel_operations ("
                            + "operation_id TEXT PRIMARY KEY,minion_id TEXT NOT NULL,owner TEXT NOT NULL,"
                            + "fuel_until INTEGER NOT NULL,hours INTEGER NOT NULL,currency TEXT NOT NULL,cost TEXT NOT NULL,"
                            + "state TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT,"
                            + "UNIQUE(minion_id,fuel_until))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minion_fuel_recovery "
                            + "ON sourcecore_minion_fuel_operations(state,updated_at)")),
            new Migration(26, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_audit_log ("
                            + "id TEXT PRIMARY KEY,actor_uuid TEXT,actor_name TEXT NOT NULL,action TEXT NOT NULL,"
                            + "target TEXT NOT NULL,outcome TEXT NOT NULL,details TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_audit_actor_time "
                            + "ON sourcecore_audit_log(actor_uuid,created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_audit_action_time "
                            + "ON sourcecore_audit_log(action,created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_audit_created_at "
                            + "ON sourcecore_audit_log(created_at DESC)")),
            new Migration(27, List.of(
                    "ALTER TABLE sourcecore_minions ADD COLUMN health_state TEXT NOT NULL DEFAULT 'ACTIVE'",
                    "ALTER TABLE sourcecore_minions ADD COLUMN last_error TEXT",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minions_due "
                            + "ON sourcecore_minions(enabled,health_state,next_cycle_at)")),
            new Migration(28, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_homes ("
                            + "id TEXT PRIMARY KEY,owner TEXT NOT NULL,name TEXT NOT NULL,name_key TEXT NOT NULL,"
                            + "world TEXT NOT NULL,x REAL NOT NULL,y REAL NOT NULL,z REAL NOT NULL,"
                            + "yaw REAL NOT NULL,pitch REAL NOT NULL,description TEXT NOT NULL DEFAULT '',"
                            + "icon TEXT NOT NULL DEFAULT 'RED_BED',favorite INTEGER NOT NULL DEFAULT 0,"
                            + "created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,UNIQUE(owner,name_key))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_homes_owner "
                            + "ON sourcecore_warp_homes(owner,created_at DESC)")),
            new Migration(29, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_back ("
                            + "owner TEXT PRIMARY KEY,world TEXT NOT NULL,x REAL NOT NULL,y REAL NOT NULL,z REAL NOT NULL,"
                            + "yaw REAL NOT NULL,pitch REAL NOT NULL,updated_at INTEGER NOT NULL)")),
            new Migration(30, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_spawns ("
                            + "spawn_key TEXT PRIMARY KEY,world TEXT NOT NULL,x REAL NOT NULL,y REAL NOT NULL,z REAL NOT NULL,"
                            + "yaw REAL NOT NULL,pitch REAL NOT NULL,set_by TEXT NOT NULL,updated_at INTEGER NOT NULL)")),
            new Migration(31, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_legacy_imports ("
                            + "source_key TEXT PRIMARY KEY,imported_at INTEGER NOT NULL,imported_rows INTEGER NOT NULL,"
                            + "source_path TEXT NOT NULL,source_fingerprint TEXT NOT NULL)")),
            new Migration(32, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_reports ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,reporter_uuid TEXT NOT NULL,reporter_name TEXT NOT NULL,"
                            + "target_uuid TEXT NOT NULL,target_name TEXT NOT NULL,reason TEXT NOT NULL,description TEXT NOT NULL,"
                            + "status TEXT NOT NULL DEFAULT 'OPEN',world TEXT,x REAL,y REAL,z REAL,"
                            + "assigned_uuid TEXT,assigned_name TEXT,resolution TEXT,"
                            + "created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_reports_status_created "
                            + "ON sourcecore_reports(status,created_at DESC,id DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_reports_target "
                            + "ON sourcecore_reports(target_uuid,created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_reports_reporter_status "
                            + "ON sourcecore_reports(reporter_uuid,status,created_at DESC)")),
            new Migration(33, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_helpop_tickets ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,player_uuid TEXT NOT NULL,player_name TEXT NOT NULL,"
                            + "subject TEXT NOT NULL,priority TEXT NOT NULL DEFAULT 'NORMAL',status TEXT NOT NULL DEFAULT 'OPEN',"
                            + "assigned_uuid TEXT,assigned_name TEXT,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_helpop_status_created "
                            + "ON sourcecore_helpop_tickets(status,priority,created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_helpop_player_status "
                            + "ON sourcecore_helpop_tickets(player_uuid,status,created_at DESC)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_helpop_messages ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,ticket_id INTEGER NOT NULL "
                            + "REFERENCES sourcecore_helpop_tickets(id) ON DELETE CASCADE,"
                            + "author_uuid TEXT,author_name TEXT NOT NULL,staff INTEGER NOT NULL,"
                            + "message TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_helpop_messages_timeline "
                            + "ON sourcecore_helpop_messages(ticket_id,id ASC)")),
            new Migration(34, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_suggestions ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,author_uuid TEXT NOT NULL,author_name TEXT NOT NULL,"
                            + "category TEXT NOT NULL,text TEXT NOT NULL,text_norm TEXT NOT NULL,"
                            + "status TEXT NOT NULL DEFAULT 'OPEN',response TEXT,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_suggestions_status "
                            + "ON sourcecore_suggestions(status,created_at DESC,id DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_suggestions_author "
                            + "ON sourcecore_suggestions(author_uuid,status,created_at DESC)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_suggestion_votes ("
                            + "suggestion_id INTEGER NOT NULL REFERENCES sourcecore_suggestions(id) ON DELETE CASCADE,"
                            + "voter_uuid TEXT NOT NULL,created_at INTEGER NOT NULL,PRIMARY KEY(suggestion_id,voter_uuid))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_suggestion_votes_count "
                            + "ON sourcecore_suggestion_votes(suggestion_id)")),
            new Migration(35, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_chat_ignores ("
                            + "owner_uuid TEXT NOT NULL,ignored_uuid TEXT NOT NULL,created_at INTEGER NOT NULL,"
                            + "PRIMARY KEY(owner_uuid,ignored_uuid),CHECK(owner_uuid<>ignored_uuid))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_chat_ignores_ignored "
                            + "ON sourcecore_chat_ignores(ignored_uuid,owner_uuid)")),
            new Migration(36, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_server_warps ("
                            + "id TEXT PRIMARY KEY,name TEXT NOT NULL,name_key TEXT NOT NULL UNIQUE,world TEXT NOT NULL,"
                            + "x REAL NOT NULL,y REAL NOT NULL,z REAL NOT NULL,yaw REAL NOT NULL,pitch REAL NOT NULL,"
                            + "created_by TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_server_warps_created "
                            + "ON sourcecore_warp_server_warps(created_at DESC)")),
            new Migration(37, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_player_warps ("
                            + "id TEXT PRIMARY KEY,owner_uuid TEXT NOT NULL,owner_name TEXT NOT NULL,"
                            + "name TEXT NOT NULL,name_key TEXT NOT NULL UNIQUE,world TEXT NOT NULL,"
                            + "x REAL NOT NULL,y REAL NOT NULL,z REAL NOT NULL,yaw REAL NOT NULL,pitch REAL NOT NULL,"
                            + "is_public INTEGER NOT NULL DEFAULT 1,visits INTEGER NOT NULL DEFAULT 0,"
                            + "created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_player_owner "
                            + "ON sourcecore_warp_player_warps(owner_uuid,created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_player_public "
                            + "ON sourcecore_warp_player_warps(is_public,name_key)")),
            new Migration(38, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_chat_mail ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,sender_uuid TEXT NOT NULL,sender_name TEXT NOT NULL,"
                            + "recipient_uuid TEXT NOT NULL,recipient_name TEXT NOT NULL,message TEXT NOT NULL,"
                            + "created_at INTEGER NOT NULL,read_at INTEGER,deleted_by_sender INTEGER NOT NULL DEFAULT 0,"
                            + "deleted_by_recipient INTEGER NOT NULL DEFAULT 0)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_chat_mail_recipient "
                            + "ON sourcecore_chat_mail(recipient_uuid,deleted_by_recipient,created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_chat_mail_sender "
                            + "ON sourcecore_chat_mail(sender_uuid,deleted_by_sender,created_at DESC)")),
            new Migration(39, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_player_notes ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,target_uuid TEXT NOT NULL,target_name TEXT NOT NULL,"
                            + "author_uuid TEXT,author_name TEXT NOT NULL,note TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_player_notes_target "
                            + "ON sourcecore_player_notes(target_uuid,created_at DESC,id DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_player_notes_author "
                            + "ON sourcecore_player_notes(author_uuid,created_at DESC)")),
            new Migration(40, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_player_snapshots ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,target_uuid TEXT NOT NULL,target_name TEXT NOT NULL,"
                            + "actor_uuid TEXT,actor_name TEXT NOT NULL,reason TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_player_snapshots_target "
                            + "ON sourcecore_player_snapshots(target_uuid,created_at DESC,id DESC)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_player_snapshot_items ("
                            + "snapshot_id INTEGER NOT NULL REFERENCES sourcecore_player_snapshots(id) ON DELETE CASCADE,"
                            + "container TEXT NOT NULL,slot INTEGER NOT NULL,item_data BLOB NOT NULL,"
                            + "PRIMARY KEY(snapshot_id,container,slot))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_player_snapshot_items_id "
                            + "ON sourcecore_player_snapshot_items(snapshot_id)")),
            new Migration(41, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_player_freezes ("
                            + "player_uuid TEXT PRIMARY KEY,player_name TEXT NOT NULL,actor_uuid TEXT,actor_name TEXT NOT NULL,"
                            + "reason TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_player_freezes_actor "
                            + "ON sourcecore_player_freezes(actor_uuid,created_at DESC)")),
            new Migration(42, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_cosmetics_owned ("
                            + "owner_uuid TEXT NOT NULL,cosmetic_type TEXT NOT NULL,cosmetic_id TEXT NOT NULL,created_at INTEGER NOT NULL,"
                            + "PRIMARY KEY(owner_uuid,cosmetic_type,cosmetic_id))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_cosmetics_owned_owner "
                            + "ON sourcecore_cosmetics_owned(owner_uuid,cosmetic_type)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_cosmetics_equipped ("
                            + "owner_uuid TEXT NOT NULL,cosmetic_type TEXT NOT NULL,cosmetic_id TEXT NOT NULL,updated_at INTEGER NOT NULL,"
                            + "PRIMARY KEY(owner_uuid,cosmetic_type))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_cosmetics_equipped_id "
                            + "ON sourcecore_cosmetics_equipped(cosmetic_type,cosmetic_id)")),
            new Migration(43, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_cosmetics_imports ("
                            + "source_key TEXT PRIMARY KEY,fingerprint TEXT NOT NULL,imported_at INTEGER NOT NULL,"
                            + "players INTEGER NOT NULL,owned INTEGER NOT NULL)")),
            new Migration(44, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_cosmetics_purchases ("
                            + "purchase_id TEXT PRIMARY KEY,owner_uuid TEXT NOT NULL,cosmetic_type TEXT NOT NULL,"
                            + "cosmetic_id TEXT NOT NULL,currency TEXT NOT NULL,amount TEXT NOT NULL,auto_equip INTEGER NOT NULL,"
                            + "state TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_cosmetics_purchase_recovery "
                            + "ON sourcecore_cosmetics_purchases(state,updated_at)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_cosmetics_purchase_active "
                            + "ON sourcecore_cosmetics_purchases(owner_uuid,cosmetic_type,cosmetic_id) "
                            + "WHERE state IN ('PREPARED','MANUAL_REVIEW')")),
            new Migration(45, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_back_history ("
                            + "owner TEXT NOT NULL,idx INTEGER NOT NULL,world TEXT NOT NULL,x REAL NOT NULL,y REAL NOT NULL,z REAL NOT NULL,"
                            + "yaw REAL NOT NULL,pitch REAL NOT NULL,reason TEXT NOT NULL,created_at INTEGER NOT NULL,"
                            + "PRIMARY KEY(owner,idx))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_back_history_time "
                            + "ON sourcecore_warp_back_history(owner,created_at DESC)")),
            new Migration(46, List.of(
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN display_name TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN description TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN icon TEXT NOT NULL DEFAULT 'ENDER_PEARL'",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN category TEXT NOT NULL DEFAULT 'general'",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN cost TEXT NOT NULL DEFAULT '0'",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN permission TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN visibility TEXT NOT NULL DEFAULT 'PUBLIC'",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN featured INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN cooldown INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN max_uses INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN visits INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN insecure INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN description TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN icon TEXT NOT NULL DEFAULT 'ENDER_PEARL'",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN category TEXT NOT NULL DEFAULT 'general'",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN price TEXT NOT NULL DEFAULT '0'",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN active INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN suspended INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN earnings TEXT NOT NULL DEFAULT '0'",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN rating_sum INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN rating_count INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN favorites INTEGER NOT NULL DEFAULT 0",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_server_favorites (player_uuid TEXT NOT NULL,warp_name TEXT NOT NULL,PRIMARY KEY(player_uuid,warp_name))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_player_favorites (player_uuid TEXT NOT NULL,warp_id TEXT NOT NULL,created_at INTEGER NOT NULL,PRIMARY KEY(player_uuid,warp_id))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_player_ratings (warp_id TEXT NOT NULL,player_uuid TEXT NOT NULL,stars INTEGER NOT NULL CHECK(stars BETWEEN 1 AND 5),created_at INTEGER NOT NULL,PRIMARY KEY(warp_id,player_uuid))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_visit_daily (warp_id INTEGER NOT NULL,day INTEGER NOT NULL,visits INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(warp_id,day))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_portals (name TEXT PRIMARY KEY,world TEXT NOT NULL,min_x INTEGER NOT NULL,min_y INTEGER NOT NULL,min_z INTEGER NOT NULL,max_x INTEGER NOT NULL,max_y INTEGER NOT NULL,max_z INTEGER NOT NULL,dest_type TEXT NOT NULL,dest_ref TEXT NOT NULL DEFAULT '',dest_world TEXT,dest_x REAL,dest_y REAL,dest_z REAL,dest_yaw REAL,dest_pitch REAL,enabled INTEGER NOT NULL DEFAULT 1,cooldown INTEGER NOT NULL DEFAULT 3,permission TEXT NOT NULL DEFAULT '',cost TEXT NOT NULL DEFAULT '0',particles INTEGER NOT NULL DEFAULT 1,insecure INTEGER NOT NULL DEFAULT 0,fill_type TEXT NOT NULL DEFAULT 'NONE',fill_material TEXT NOT NULL DEFAULT '',particle TEXT NOT NULL DEFAULT '',particle_mode TEXT NOT NULL DEFAULT 'EDGES',particle_count INTEGER NOT NULL DEFAULT 1,sound_enter TEXT NOT NULL DEFAULT '',sound_arrive TEXT NOT NULL DEFAULT '',sound_volume REAL NOT NULL DEFAULT 1,sound_pitch REAL NOT NULL DEFAULT 1,commands TEXT NOT NULL DEFAULT '')",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_portals_world ON sourcecore_warp_portals(world,enabled)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_portal_commands (portal_name TEXT NOT NULL,position INTEGER NOT NULL,command TEXT NOT NULL,PRIMARY KEY(portal_name,position),FOREIGN KEY(portal_name) REFERENCES sourcecore_warp_portals(name) ON DELETE CASCADE)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_player_preferences (player_uuid TEXT PRIMARY KEY,language TEXT,tp_enabled INTEGER NOT NULL DEFAULT 1,last_seen INTEGER NOT NULL DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_tp_ignores (player_uuid TEXT NOT NULL,ignored_uuid TEXT NOT NULL,PRIMARY KEY(player_uuid,ignored_uuid))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_activity (id INTEGER PRIMARY KEY AUTOINCREMENT,created_at INTEGER NOT NULL,actor_uuid TEXT,actor_name TEXT,action TEXT NOT NULL,detail TEXT NOT NULL DEFAULT '')")),
            new Migration(47, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_server_uses (warp_name TEXT NOT NULL,player_uuid TEXT NOT NULL,uses INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(warp_name,player_uuid))")),
            new Migration(48, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_payment_operations (operation_id TEXT PRIMARY KEY,owner_uuid TEXT NOT NULL,warp_name TEXT NOT NULL,escrow_id TEXT NOT NULL UNIQUE,amount TEXT NOT NULL,currency TEXT NOT NULL,state TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_payment_recovery ON sourcecore_warp_payment_operations(state,updated_at)")),
            new Migration(49, List.of(
                    "ALTER TABLE sourcecore_warp_payment_operations ADD COLUMN beneficiary_account TEXT NOT NULL DEFAULT 'treasury:main'")),
            new Migration(50, List.of(
                    "ALTER TABLE sourcecore_warp_payment_operations ADD COLUMN stats_applied INTEGER NOT NULL DEFAULT 0")),
            new Migration(51, List.of(
                    "ALTER TABLE sourcecore_warp_server_warps ADD COLUMN cost_currency TEXT NOT NULL DEFAULT 'coins'",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN price_currency TEXT NOT NULL DEFAULT 'coins'",
                    "ALTER TABLE sourcecore_warp_player_warps ADD COLUMN earnings_currency TEXT NOT NULL DEFAULT 'coins'",
                    "CREATE TABLE IF NOT EXISTS sourcecore_warp_player_earnings (warp_id TEXT NOT NULL,currency TEXT NOT NULL,amount TEXT NOT NULL DEFAULT '0',PRIMARY KEY(warp_id,currency))",
                    "INSERT OR IGNORE INTO sourcecore_warp_player_earnings(warp_id,currency,amount) "
                            + "SELECT id,earnings_currency,earnings FROM sourcecore_warp_player_warps")),
            new Migration(52, List.of(
                    "ALTER TABLE sourcecore_warp_payment_operations ADD COLUMN target_type TEXT NOT NULL DEFAULT 'SERVER_WARP'",
                    "UPDATE sourcecore_warp_payment_operations SET target_type='PLAYER_WARP' WHERE beneficiary_account LIKE 'player:%'",
                    "ALTER TABLE sourcecore_warp_portals ADD COLUMN cost_currency TEXT NOT NULL DEFAULT 'coins'",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_payment_target "
                            + "ON sourcecore_warp_payment_operations(target_type,warp_name,state)")),
            new Migration(53, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_player_favorites_warp "
                            + "ON sourcecore_warp_player_favorites(warp_id,player_uuid)")),
            new Migration(54, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_server_favorites_warp "
                            + "ON sourcecore_warp_server_favorites(warp_name,player_uuid)")),
            new Migration(55, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auction_review "
                            + "ON sourcecore_economy_auction_operations(state,updated_at,operation_id)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_auction_recovery "
                            + "ON sourcecore_economy_auction_operations(kind,created_at,operation_id,state)")),
            new Migration(56, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_warp_payment_recovery_cursor "
                            + "ON sourcecore_warp_payment_operations(state,updated_at,operation_id)")),
            new Migration(57, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_punishments ("
                            + "id TEXT PRIMARY KEY,target_uuid TEXT NOT NULL,target_name TEXT NOT NULL,"
                            + "actor_uuid TEXT,actor_name TEXT NOT NULL,type TEXT NOT NULL,reason TEXT NOT NULL,"
                            + "created_at INTEGER NOT NULL,expires_at INTEGER,active INTEGER NOT NULL DEFAULT 1,"
                            + "revoked_at INTEGER,revoked_by_uuid TEXT,revoked_by_name TEXT,revoke_reason TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_punishments_target_active "
                            + "ON sourcecore_punishments(target_uuid,active,created_at DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_punishments_active_expiry "
                            + "ON sourcecore_punishments(active,expires_at,type)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_punishments_actor_time "
                            + "ON sourcecore_punishments(actor_uuid,created_at DESC)")),
            new Migration(58, List.of(
                    "ALTER TABLE sourcecore_minion_operations ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_minion_operations ADD COLUMN last_error TEXT",
                    "UPDATE sourcecore_minion_operations SET updated_at=created_at WHERE updated_at=0",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_minion_operations_recovery "
                            + "ON sourcecore_minion_operations(state,updated_at,operation_id)")),
            new Migration(59, List.of(
                    "ALTER TABLE sourcecore_economy_subsidies ADD COLUMN next_attempt_at INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_economy_subsidies ADD COLUMN last_error TEXT",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_subsidies_due "
                            + "ON sourcecore_economy_subsidies(active,next_attempt_at,last_paid)")),
            new Migration(60, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_staff_mode_sessions ("
                            + "player_uuid TEXT PRIMARY KEY,player_name TEXT NOT NULL,snapshot_data BLOB NOT NULL,"
                            + "game_mode TEXT NOT NULL,allow_flight INTEGER NOT NULL,flying INTEGER NOT NULL,"
                            + "invulnerable INTEGER NOT NULL,collidable INTEGER NOT NULL,can_pickup INTEGER NOT NULL,"
                            + "state TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_staff_mode_state "
                            + "ON sourcecore_staff_mode_sessions(state,updated_at)")),
            new Migration(61, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_rewards_trigger "
                            + "ON sourcecore_economy_rewards(active,trigger_type,trigger_key,id)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_reward_cooldowns_player "
                            + "ON sourcecore_economy_reward_cooldowns(player,last)")),
            new Migration(62, List.of(
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_projects_resolution "
                            + "ON sourcecore_economy_treasury_projects(status,voting_ends,id)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_votes_project "
                            + "ON sourcecore_economy_treasury_votes(project_id,vote,voter)")),
            new Migration(63, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_wealth_tax_runs ("
                            + "player_uuid TEXT NOT NULL,currency_id TEXT NOT NULL,last_assessed INTEGER NOT NULL,"
                            + "assessed_balance TEXT NOT NULL,tax_amount TEXT NOT NULL,operation_id TEXT,"
                            + "PRIMARY KEY(player_uuid,currency_id))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_wealth_tax_due "
                            + "ON sourcecore_economy_wealth_tax_runs(currency_id,last_assessed,player_uuid)")),
            new Migration(64, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_market_purchases ("
                            + "operation_id TEXT PRIMARY KEY,player TEXT NOT NULL,product_id INTEGER NOT NULL,"
                            + "quantity INTEGER NOT NULL,subtotal TEXT NOT NULL,tax TEXT NOT NULL,total TEXT NOT NULL,"
                            + "currency TEXT NOT NULL,created_at INTEGER NOT NULL,state TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_market_purchases_player "
                            + "ON sourcecore_economy_market_purchases(player,created_at DESC)")),
            new Migration(65, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_pshop_purchases ("
                            + "operation_id TEXT PRIMARY KEY,player TEXT NOT NULL,shop_id INTEGER NOT NULL,item_id INTEGER NOT NULL,"
                            + "quantity INTEGER NOT NULL,subtotal TEXT NOT NULL,tax TEXT NOT NULL,seller_tax TEXT NOT NULL,total TEXT NOT NULL,"
                            + "currency TEXT NOT NULL,created_at INTEGER NOT NULL,state TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_pshop_purchases_player "
                            + "ON sourcecore_economy_pshop_purchases(player,created_at DESC)")),
            new Migration(66, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_trader_receipts ("
                            + "operation_id TEXT PRIMARY KEY,player TEXT NOT NULL,offer_id INTEGER NOT NULL,"
                            + "cost TEXT NOT NULL,cost_currency TEXT NOT NULL,reward TEXT NOT NULL,"
                            + "reward_currency TEXT NOT NULL,created_at INTEGER NOT NULL,state TEXT NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_trader_receipts_player "
                            + "ON sourcecore_economy_trader_receipts(player,created_at DESC)")),
            new Migration(67, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_economy_pshop_listing_ops ("
                            + "operation_id TEXT PRIMARY KEY,token TEXT NOT NULL UNIQUE,owner TEXT NOT NULL,shop_id INTEGER NOT NULL,"
                            + "item_data TEXT NOT NULL,material TEXT NOT NULL,item_name TEXT NOT NULL,price TEXT NOT NULL,"
                            + "quantity INTEGER NOT NULL,currency TEXT NOT NULL,state TEXT NOT NULL,listing_id INTEGER,"
                            + "created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_pshop_listing_recovery "
                            + "ON sourcecore_economy_pshop_listing_ops(owner,state,created_at)")),
            new Migration(68, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_chat_imports ("
                            + "source_key TEXT PRIMARY KEY,fingerprint TEXT NOT NULL,imported_at INTEGER NOT NULL,records INTEGER NOT NULL)")),
            new Migration(69, List.of(
                    "ALTER TABLE sourcecore_player_notes ADD COLUMN edited_at INTEGER",
                    "ALTER TABLE sourcecore_player_notes ADD COLUMN edited_by TEXT",
                    "CREATE TABLE IF NOT EXISTS sourcecore_admin_imports ("
                            + "source_key TEXT PRIMARY KEY,fingerprint TEXT NOT NULL,imported_at INTEGER NOT NULL,"
                            + "punishments INTEGER NOT NULL,notes INTEGER NOT NULL,audit_entries INTEGER NOT NULL)")),
            new Migration(70, List.of(
                    "ALTER TABLE sourcecore_reports ADD COLUMN reporter_notified INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_helpop_tickets ADD COLUMN category TEXT NOT NULL DEFAULT 'general'",
                    "ALTER TABLE sourcecore_helpop_messages ADD COLUMN player_notified INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE sourcecore_suggestions ADD COLUMN author_notified INTEGER NOT NULL DEFAULT 1",
                    "CREATE TABLE IF NOT EXISTS sourcecore_report_comments ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,report_id INTEGER NOT NULL REFERENCES sourcecore_reports(id) ON DELETE CASCADE,"
                            + "author_uuid TEXT,author_name TEXT NOT NULL,text TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_report_comments "
                            + "ON sourcecore_report_comments(report_id,id ASC)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_suggestion_comments ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,suggestion_id INTEGER NOT NULL REFERENCES sourcecore_suggestions(id) ON DELETE CASCADE,"
                            + "author_uuid TEXT,author_name TEXT NOT NULL,text TEXT NOT NULL,created_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_suggestion_comments "
                            + "ON sourcecore_suggestion_comments(suggestion_id,id ASC)")),
            new Migration(71, List.of(
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN reports INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN report_comments INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN helpop_tickets INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN helpop_messages INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN suggestions INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN suggestion_votes INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN suggestion_comments INTEGER NOT NULL DEFAULT 0")),
            new Migration(72, List.of(
                    "ALTER TABLE sourcecore_chat_mail ADD COLUMN legacy_source TEXT",
                    "ALTER TABLE sourcecore_chat_mail ADD COLUMN legacy_id TEXT",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_sourcecore_chat_mail_legacy_identity "
                            + "ON sourcecore_chat_mail(legacy_source,legacy_id) "
                            + "WHERE legacy_source IS NOT NULL AND legacy_id IS NOT NULL")),
            new Migration(73, List.of(
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN preferences INTEGER NOT NULL DEFAULT 0")),
            new Migration(74, List.of(
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN inventory_snapshots INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN snapshot_items INTEGER NOT NULL DEFAULT 0")),
            new Migration(75, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_games_players ("
                            + "uuid TEXT PRIMARY KEY,name TEXT NOT NULL,played INTEGER NOT NULL DEFAULT 0,"
                            + "wins INTEGER NOT NULL DEFAULT 0,losses INTEGER NOT NULL DEFAULT 0,score INTEGER NOT NULL DEFAULT 0,"
                            + "game_points INTEGER NOT NULL DEFAULT 0,streak INTEGER NOT NULL DEFAULT 0,best_streak INTEGER NOT NULL DEFAULT 0)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_games_game_stats ("
                            + "uuid TEXT NOT NULL,game TEXT NOT NULL,played INTEGER NOT NULL DEFAULT 0,"
                            + "wins INTEGER NOT NULL DEFAULT 0,score INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(uuid,game))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_games_stats_game "
                            + "ON sourcecore_games_game_stats(game,wins DESC,score DESC)",
                    "CREATE TABLE IF NOT EXISTS sourcecore_games_match_results ("
                            + "match_id TEXT NOT NULL,uuid TEXT NOT NULL,game TEXT NOT NULL,recorded_at INTEGER NOT NULL,"
                            + "PRIMARY KEY(match_id,uuid))",
                    "CREATE TABLE IF NOT EXISTS sourcecore_games_imports ("
                            + "source_key TEXT PRIMARY KEY,fingerprint TEXT NOT NULL,imported_at INTEGER NOT NULL,"
                            + "players INTEGER NOT NULL,game_stats INTEGER NOT NULL)")),
            new Migration(76, List.of(
                    "ALTER TABLE sourcecore_admin_imports ADD COLUMN staff_mode INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE sourcecore_staff_mode_sessions ADD COLUMN world TEXT",
                    "ALTER TABLE sourcecore_staff_mode_sessions ADD COLUMN x REAL",
                    "ALTER TABLE sourcecore_staff_mode_sessions ADD COLUMN y REAL",
                    "ALTER TABLE sourcecore_staff_mode_sessions ADD COLUMN z REAL",
                    "ALTER TABLE sourcecore_staff_mode_sessions ADD COLUMN yaw REAL",
                    "ALTER TABLE sourcecore_staff_mode_sessions ADD COLUMN pitch REAL",
                    "ALTER TABLE sourcecore_staff_mode_sessions ADD COLUMN vanished_before INTEGER NOT NULL DEFAULT 0")),
            new Migration(77, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_chat_mail_attachments ("
                            + "mail_id INTEGER PRIMARY KEY REFERENCES sourcecore_chat_mail(id) ON DELETE CASCADE,"
                            + "legacy_source TEXT NOT NULL,legacy_id TEXT NOT NULL,item_data BLOB NOT NULL,"
                            + "item_amount INTEGER NOT NULL CHECK(item_amount BETWEEN 1 AND 127),"
                            + "state TEXT NOT NULL DEFAULT 'AVAILABLE',imported_at INTEGER NOT NULL,claimed_at INTEGER,"
                            + "claim_operation_id TEXT,last_error TEXT,UNIQUE(legacy_source,legacy_id))",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_chat_mail_attachments_state "
                            + "ON sourcecore_chat_mail_attachments(state,imported_at,mail_id)")),
            new Migration(78, List.of(
                    "ALTER TABLE sourcecore_economy_bazaar_orders ADD COLUMN escrow_id TEXT",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_economy_bazaar_escrow "
                            + "ON sourcecore_economy_bazaar_orders(escrow_id,state)")),
            new Migration(79, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_games_pending_commands ("
                            + "operation_id TEXT PRIMARY KEY,owner_uuid TEXT NOT NULL,player_name TEXT NOT NULL,"
                            + "game_id TEXT NOT NULL,command TEXT NOT NULL,execution_mode TEXT NOT NULL,"
                            + "state TEXT NOT NULL DEFAULT 'PENDING',created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,last_error TEXT)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_games_pending_commands_owner "
                            + "ON sourcecore_games_pending_commands(owner_uuid,state,created_at,operation_id)")),
            new Migration(80, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_chat_nicknames ("
                            + "owner_uuid TEXT PRIMARY KEY,nickname TEXT NOT NULL,nickname_lower TEXT NOT NULL UNIQUE,"
                            + "updated_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_chat_nicknames_lower "
                            + "ON sourcecore_chat_nicknames(nickname_lower)")),
            new Migration(81, List.of(
                    "ALTER TABLE player_data ADD COLUMN mentions INTEGER NOT NULL DEFAULT 1"))
,            new Migration(82, List.of(
                    "ALTER TABLE player_data ADD COLUMN chat_enabled INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE player_data ADD COLUMN private_messages_enabled INTEGER NOT NULL DEFAULT 1")),
            new Migration(83, List.of(
                    "CREATE TABLE IF NOT EXISTS sourcecore_chat_history ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                            + "player_uuid TEXT NOT NULL,"
                            + "player_name TEXT NOT NULL,"
                            + "world TEXT NOT NULL,"
                            + "message TEXT NOT NULL,"
                            + "sent_at INTEGER NOT NULL)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_chat_history_player_time "
                            + "ON sourcecore_chat_history(player_uuid, sent_at DESC, id DESC)",
                    "CREATE INDEX IF NOT EXISTS idx_sourcecore_chat_history_retention "
                            + "ON sourcecore_chat_history(sent_at)"))
    );

    private Migrations() {
    }

    public static int latestVersion() {
        return ALL.get(ALL.size() - 1).version();
    }

    public static int currentVersion(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)");
        }
        try (PreparedStatement ps = connection.prepareStatement("SELECT MAX(version) FROM schema_version");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Aplica las migraciones pendientes, cada una dentro de su propia transacción. */
    public static void apply(Connection connection) throws SQLException {
        int current = currentVersion(connection);
        if (current > latestVersion()) {
            throw new SQLException("La base de datos utiliza un esquema más reciente (" + current
                    + ") que el compatible con esta versión de SourceCore (" + latestVersion()
                    + "). Se cancela el inicio para evitar degradar o dañar los datos.");
        }
        boolean previousAutoCommit = connection.getAutoCommit();
        if (!previousAutoCommit) {
            throw new SQLException("Las migraciones no pueden ejecutarse dentro de una transacción existente.");
        }
        Throwable failure = null;
        boolean connectionUsable = true;
        try {
            connection.setAutoCommit(false);
            for (Migration migration : ALL) {
                if (migration.version() <= current) {
                    continue;
                }
                try {
                    for (String sql : migration.statements()) {
                        try (Statement st = connection.createStatement()) {
                            st.execute(sql);
                        }
                    }
                    try (PreparedStatement ps = connection.prepareStatement("INSERT INTO schema_version(version) VALUES (?)")) {
                        ps.setInt(1, migration.version());
                        ps.executeUpdate();
                    }
                    connection.commit();
                } catch (SQLException ex) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        if (rollbackFailure != ex) {
                            ex.addSuppressed(rollbackFailure);
                        }
                        // No restauramos autoCommit: JDBC podría confirmar cambios que no se pudieron revertir.
                        connectionUsable = false;
                        try {
                            connection.close();
                        } catch (SQLException closeFailure) {
                            ex.addSuppressed(closeFailure);
                        }
                    }
                    throw ex;
                }
            }
        } catch (SQLException | RuntimeException | Error ex) {
            failure = ex;
            throw ex;
        } finally {
            if (connectionUsable) {
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException restoreFailure) {
                    if (failure != null) {
                        if (failure != restoreFailure) {
                            failure.addSuppressed(restoreFailure);
                        }
                    } else {
                        throw restoreFailure;
                    }
                }
            }
        }
    }
}
