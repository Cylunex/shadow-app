// Run with Node.js 24+ and the published Life contract directory.
import { readFile, writeFile } from "node:fs/promises";
import { resolve } from "node:path";
import { parseArgs } from "node:util";

const {values} = parseArgs({options:{contracts:{type:"string"},check:{type:"boolean"}}, strict:true});
if (!values.contracts) throw new Error("Pass --contracts <Life generated-contract directory>.");
const load = async (name: string) => JSON.parse(await readFile(resolve(values.contracts!, name), "utf8"));
const {capabilities} = await load("capabilities.json");
const http = await load("http-results.json");
type JsonSchema = {
  type?: string | string[];
  anyOf?: JsonSchema[];
  oneOf?: JsonSchema[];
  const?: string | number | boolean;
  enum?: string[];
  properties?: Record<string, JsonSchema>;
  required?: string[];
  items?: JsonSchema;
  additionalProperties?: boolean | JsonSchema;
};
const kotlinDefinitions: string[] = [];
const defined = new Set<string>();
const pascal = (value: string) => value.split(/[^A-Za-z0-9]+/u).filter(Boolean).map((part) => part[0]!.toUpperCase() + part.slice(1)).join("");
const camel = (value: string) => { const name = pascal(value); return name[0]!.toLowerCase() + name.slice(1); };
function kotlinType(schema: JsonSchema, name: string): string {
  if (schema.anyOf) {
    const concrete = schema.anyOf.filter((item) => item.type !== "null");
    if (concrete.length === 1 && concrete.length !== schema.anyOf.length) return `${kotlinType(concrete[0]!, name)}?`;
    if (concrete.length > 1) return defineUnion(concrete, name);
  }
  if (Array.isArray(schema.type)) {
    const concrete = schema.type.filter((type) => type !== "null");
    if (concrete.length === 1 && concrete.length !== schema.type.length) return `${kotlinType({ ...schema, type: concrete[0]! }, name)}?`;
  }
  if (schema.oneOf) return defineUnion(schema.oneOf, name);
  if (schema.enum) {
    if (!defined.has(name)) {
      defined.add(name);
      kotlinDefinitions.push(`@Serializable\nenum class ${name}(val wireValue: String) {\n${schema.enum.map((value) => `  @SerialName(${JSON.stringify(value)}) ${pascal(value)}(${JSON.stringify(value)})`).join(",\n")}\n}`);
    }
    return name;
  }
  if (schema.type === "array") return `List<${kotlinType(schema.items ?? {}, name)}>`;
  if (schema.type === "object" && !schema.properties && schema.additionalProperties) return "JsonObject";
  if (schema.type === "object" || schema.properties) { defineObject(schema, name); return name; }
  if (schema.type === "integer") return "Long";
  if (schema.type === "number") return "Double";
  if (schema.type === "boolean") return "Boolean";
  if (schema.type === "string") return "String";
  if (typeof schema.const === "string") return "String";
  if (typeof schema.const === "number") return Number.isInteger(schema.const) ? "Long" : "Double";
  if (typeof schema.const === "boolean") return "Boolean";
  return "JsonElement";
}
function defineUnion(branches: JsonSchema[], name: string): string {
  if (defined.has(name)) return name;
  const candidates=Object.keys(branches[0]?.properties??{}).filter(key=>branches.every(branch=>typeof branch.properties?.[key]?.const==="string"));
  const discriminator=candidates[0];
  if(!discriminator)return "JsonElement";
  defined.add(name);
  kotlinDefinitions.push(`@Serializable\n@JsonClassDiscriminator(${JSON.stringify(discriminator)})\nsealed interface ${name}`);
  for(const branch of branches){
    const serialName=String(branch.properties?.[discriminator]?.const),variantName=`${name}${pascal(serialName)}`;
    defineObject(branch,variantName,{exclude:new Set([discriminator]),extends:name,serialName});
  }
  return name;
}
function defineObject(schema: JsonSchema, name: string,options?:{exclude?:ReadonlySet<string>;extends?:string;serialName?:string}): void {
  if (defined.has(name)) return;
  defined.add(name);
  const properties = schema.properties ?? {};
  const required = new Set(schema.required ?? []);
  const fields = Object.entries(properties).filter(([wire])=>!options?.exclude?.has(wire)).map(([wire, value]) => {
    const candidate = camel(wire);
    const local = ["protected","private","public","internal","object","class","when","is","in","fun","val","var"].includes(candidate)?candidate+"Value":candidate;
    const child = value.type === "array" ? `${name}${pascal(wire)}Entry` : `${name}${pascal(wire)}`;
    const type = kotlinType(value, child);
    const optional = !required.has(wire);
    const propertyType = optional && !type.endsWith("?") ? `${type}?` : type;
    return `  @SerialName(${JSON.stringify(wire)}) val ${local}: ${propertyType}${optional ? " = null" : ""}`;
  });
  const serialName=options?.serialName?`@SerialName(${JSON.stringify(options.serialName)})\n`:"";
  kotlinDefinitions.push(`@Serializable\n${serialName}data class ${name}(\n${fields.join(",\n")}\n)${options?.extends?`: ${options.extends}`:""}`);
}
const models: [string, string][] = [
  ["agent.intentions", "FoundationListDto"],
  ["money.records", "DomainRecordsResultDto"],
  ["life.planning_agenda", "PlanningAgendaResultDto"],
  ["notifications.list", "NotificationsResultDto"],
  ["life.today", "LifeTodayResultDto"],
  ["life.timeline", "LifeTimelineResultDto"],
  ["life.day", "LifeDayResultDto"],
  ["life.memories", "LifeMemoriesResultDto"],
  ["life.search", "LifeSearchResultDto"],
  ["life.consumption_stats", "ConsumptionStatsResultDto"],
  ["life.list_meals", "ListMealsResultDto"],
  ["health.sources", "HealthSourcesResultDto"],
  ["life.projects", "LifeProjectsResultDto"],
  ["life.owned_items", "OwnedItemsResultDto"],
  ["life.reviews", "LifeReviewsResultDto"],
  ["agent.threads", "AgentThreadsResultDto"],
  ["agent.thread_messages", "AgentThreadMessagesResultDto"],
  ["money.service_cards", "ServiceCardsResultDto"],
  ["money.planning", "MoneyPlanningResultDto"],
  ["life.merchant_menu", "MerchantMenuResultDto"],
  ["life.diet_review", "DietReviewResultDto"],
  ["life.meal_diet_review", "MealDietReviewResultDto"],
  ["life.meal_planning", "MealPlanningResultDto"],
  ["money.foreign_entries", "ForeignEntriesResultDto"],
  ["travel.workspace", "TravelWorkspaceResultDto"],
  ["projects.directory", "ProjectDirectoryResultDto"],
  ["library.get_item", "LibraryItemResultDto"],
  ["travel.get_trip", "TravelTripResultDto"],
  ["life.capture_moments", "CaptureMomentsResultDto"],
  ["life.capture_takeout", "TakeoutContextDto"],
  ["life.capture_insights", "CaptureInsightsResultDto"],
  ["life.capture_policy", "CapturePolicyResultDto"],
  ["life.capture_search", "CaptureSearchResultDto"],
  ["life.capture_export", "CaptureExportResultDto"],
  ["life.activity_source", "ActivitySourceResultDto"],
  ["life.capture_workspace", "CaptureWorkspaceResultDto"],
  ["life.activity_order", "ActivityOrderResultDto"],
  ["life.activities", "ActivitiesResultDto"],
  ["life.get_record", "LifeRecordResultDto"],
  ["health.get_record", "HealthRecordResultDto"],
  ["health.release_history", "HealthReleaseHistoryResultDto"],
  ["health.daily", "HealthDailyResultDto"],
  ["health.week", "HealthWeekResultDto"],
  ["health.sleep_insights", "HealthSleepInsightsResultDto"],
];
for (const [name, type] of models) {
  const schema = capabilities[name]?.result_schema ?? http[name];
  if (!schema) throw new Error(`Missing Life result schema: ${name}`);
  kotlinType(schema, type);
}
const kotlinContent = `// Generated by @shadow/contracts. Do not edit.\n@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)\n\npackage com.shadow.life\n\nimport kotlinx.serialization.SerialName\nimport kotlinx.serialization.Serializable\nimport kotlinx.serialization.json.JsonClassDiscriminator\nimport kotlinx.serialization.json.JsonElement\nimport kotlinx.serialization.json.JsonObject\n\n${kotlinDefinitions.join("\n\n")}\n`;
const target = resolve(import.meta.dirname, "../life/model/src/main/java/com/shadow/life/GeneratedApiDtos.kt");
if (values.check) {
  if (await readFile(target, "utf8") !== kotlinContent) throw new Error("Life Android models need regeneration.");
} else await writeFile(target, kotlinContent);
