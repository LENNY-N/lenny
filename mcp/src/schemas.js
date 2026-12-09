import { z } from "zod";

const localTime = z.string().regex(/^([01][0-9]|2[0-3]):[0-5][0-9]$/, "Use HH:mm in Addis Ababa time.");
const shortText = z.string().trim().min(1).max(160);
const nonNegativeInteger = z.int().nonnegative();
const categoryName = z.object({ en: z.string(), am: z.string() });
const categorySummary = z.object({ id: z.uuid(), parentId: z.uuid().nullish(), name: categoryName });

const categoryTree = categorySummary.extend({
  get subcategories() {
    return z.array(categoryTree).default([]);
  },
});
export const categoriesResult = z.object({ categories: z.array(categoryTree) });

export const providerInput = z.strictObject({
  categoryId: z.uuid().optional().describe("Category or subcategory ID from list_categories."),
  gender: z.enum(["MALE", "FEMALE"]).optional().describe("Filter by the provider's selected gender."),
  serviceArea: shortText.optional().describe("Service district name, for example Bole or ቦሌ."),
  query: shortText.optional().describe("Service or provider search text in English or Amharic."),
  available: z.boolean().optional().describe("Filter by the provider's current availability setting."),
  requestedDate: z.iso.date().optional().describe("Requested date in Addis Ababa, formatted YYYY-MM-DD."),
  startTime: localTime.optional().describe("Start of the requested local time window."),
  endTime: localTime.optional().describe("End of the requested local time window."),
  sort: z.enum(["recent", "rating", "experience", "recommended"]).default("recent")
    .describe("recommended requires categoryId and serviceArea and uses Lenny's ranking."),
  budgetMax: z.number().positive().max(9_999_999_999.99)
    .refine((amount) => amount === Number(amount.toFixed(2)), "Use an ETB amount with up to two decimal places.")
    .optional().describe("Preferred budget in ETB, used with sort=recommended."),
  minRating: z.number().min(1).max(5).optional(),
  minExperience: z.int().min(0).max(80).optional(),
  page: z.int().min(0).max(10_000).default(0),
  size: z.int().min(1).max(20).default(5),
});

const provider = z.object({
  providerId: z.uuid(),
  gender: z.enum(["MALE", "FEMALE"]).nullish(),
  fullName: z.string().nullish(),
  professionalTitle: z.string().nullish(),
  categories: z.array(categorySummary),
  serviceArea: z.string(),
  districts: z.array(z.object({ id: z.string(), name: z.string(), nameAm: z.string().optional() })).optional(),
  coversAllAddisAbaba: z.boolean(),
  available: z.boolean(),
  availability: z.array(z.object({
    dayOfWeek: z.string(),
    startTime: z.string(),
    endTime: z.string(),
  })),
  experienceYears: nonNegativeInteger,
  averageRating: z.number().nullish(),
  ratingCount: nonNegativeInteger,
  startingRateEtb: z.number().nullish(),
  reliability: z.object({
    completedBookings: nonNegativeInteger,
    eligibleConcludedBookings: nonNegativeInteger,
    completionRate: z.number().nullish(),
    invitationResponseSampleSize: nonNegativeInteger,
    typicalInvitationResponseSeconds: nonNegativeInteger.nullish(),
  }).optional(),
  recommendation: z.object({
    matchScore: z.number(),
    locationPoints: z.number(),
    ratingPoints: z.number(),
    experiencePoints: z.number(),
    pricePoints: z.number(),
    reliabilityPoints: z.number(),
  }).nullish(),
});

export const providersPage = z.object({
  items: z.array(provider).max(20),
  page: nonNegativeInteger,
  size: nonNegativeInteger,
  totalItems: nonNegativeInteger,
  totalPages: nonNegativeInteger,
  hasNext: z.boolean(),
});
export const providersResult = providersPage.extend({
  availabilityNote: z.string(),
});

export const healthResult = z.object({
  status: z.enum(["UP", "DOWN", "UNKNOWN", "UNREACHABLE"]),
  httpStatus: z.int().nullable(),
  message: z.string(),
});
